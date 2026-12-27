package com.bloodaura.workspace.cinema

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Stateful controller for the XREAL Aura Spatial IMAX Cinema Engine.
 *
 * Owns playback transport, aspect/stereo switching, curved screen geometry,
 * seat distance, automatic Level-5 electrochromic blackout dimming, reactive
 * additive-optics ambient backlight, comfort-cone subtitle depth, the 7.1.4
 * Bose virtual speaker matrix and streaming/local source presets.
 *
 * Every mutation recomputes the geometry snapshot and emits a new immutable
 * [CinemaSessionState] through [state].
 */
class SpatialCinemaEngine(
    initialSourcePreset: CinemaSourcePreset = CinemaSourcePreset.LOCAL_MEDIA,
    private val onDimmingChanged: (level: Int, auto: Boolean) -> Unit = { _, _ -> },
    private val onStateChanged: (CinemaSessionState) -> Unit = {},
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val _state: MutableStateFlow<CinemaSessionState>
    val state: StateFlow<CinemaSessionState> get() = _state

    private var lastAmbientSamples: AmbientRimSamples = initialSourcePreset.defaultEnvironment.ambientRim
    private var lastAmbientIntensity: Float = DEFAULT_AMBIENT_INTENSITY

    init {
        val idle = CinemaSessionState.idle(initialSourcePreset, nowMillis())
        _state = MutableStateFlow(recompute(idle, bumpRevision = false, updatedAt = idle.updatedAtMillis))
    }

    val current: CinemaSessionState get() = _state.value

    // ── Playback transport ───────────────────────────────────────────────────

    fun play(): CinemaSessionState = update { it.copy(isPlaying = true) }

    fun pause(): CinemaSessionState = update { it.copy(isPlaying = false) }

    fun togglePlayback(): CinemaSessionState = update { it.copy(isPlaying = !it.isPlaying) }

    fun seekTo(seconds: Double): CinemaSessionState = update { state ->
        val target = if (seconds.isNaN()) {
            state.positionSec
        } else {
            seconds.coerceIn(0.0, state.durationSec.coerceAtLeast(0.0))
        }
        state.copy(positionSec = target)
    }

    fun seekBy(deltaSeconds: Double): CinemaSessionState = update { state ->
        val target = if (deltaSeconds.isNaN()) {
            state.positionSec
        } else {
            (state.positionSec + deltaSeconds).coerceIn(0.0, state.durationSec.coerceAtLeast(0.0))
        }
        state.copy(positionSec = target)
    }

    /** Advances the playback clock by [deltaSeconds]; pauses cleanly at the end. */
    fun advancePlayback(deltaSeconds: Double): CinemaSessionState = update { state ->
        if (deltaSeconds.isNaN() || deltaSeconds < 0.0) {
            state
        } else {
            val duration = state.durationSec.coerceAtLeast(0.0)
            val nextPosition = (state.positionSec + deltaSeconds).coerceIn(0.0, duration)
            val ended = duration > 0.0 && nextPosition >= duration
            state.copy(
                positionSec = nextPosition,
                isPlaying = if (ended) false else state.isPlaying,
            )
        }
    }

    fun nextChapter(): CinemaSessionState = update { state ->
        if (state.chapters.isEmpty()) return@update state
        val currentIndex = MediaChapter.indexFor(state.chapters, state.positionSec)
        val nextIndex = (currentIndex + 1).coerceAtMost(state.chapters.lastIndex)
        if (nextIndex == currentIndex) {
            state
        } else {
            val start = state.chapters[nextIndex].startSeconds
            state.copy(positionSec = start.coerceIn(0.0, state.durationSec.coerceAtLeast(0.0)))
        }
    }

    fun previousChapter(): CinemaSessionState = update { state ->
        if (state.chapters.isEmpty()) return@update state
        val currentIndex = MediaChapter.indexFor(state.chapters, state.positionSec)
        val chapterStart = state.chapters[currentIndex].startSeconds
        val targetIndex = if (state.positionSec - chapterStart > 5.0) {
            currentIndex
        } else {
            (currentIndex - 1).coerceAtLeast(0)
        }
        val start = state.chapters[targetIndex].startSeconds
        state.copy(positionSec = start.coerceIn(0.0, state.durationSec.coerceAtLeast(0.0)))
    }

    fun selectChapter(index: Int): CinemaSessionState = update { state ->
        if (state.chapters.isEmpty()) return@update state
        val safeIndex = index.coerceIn(0, state.chapters.lastIndex)
        val start = state.chapters[safeIndex].startSeconds
        state.copy(positionSec = start.coerceIn(0.0, state.durationSec.coerceAtLeast(0.0)))
    }

    fun loadMedia(
        title: String,
        chapters: List<MediaChapter>,
        autoplay: Boolean = false,
    ): CinemaSessionState {
        val sorted = chapters.sortedBy { it.startSeconds }
        val end = sorted.lastOrNull()?.endSeconds ?: 0.0
        return update { state ->
            state.copy(
                title = title,
                chapters = sorted,
                durationSec = end,
                positionSec = 0.0,
                currentChapterIndex = 0,
                isPlaying = autoplay,
            )
        }
    }

    // ── Screen geometry & aspect switching ───────────────────────────────────

    fun setAspectRatio(aspectRatio: CinemaAspectRatio): CinemaSessionState = update { state ->
        state.copy(
            aspectRatio = aspectRatio,
            stereo3dEnabled = aspectRatio.isStereo3d,
            last2dAspectRatio = if (aspectRatio.isStereo3d) state.last2dAspectRatio else aspectRatio,
        )
    }

    fun setStereo3dEnabled(
        enabled: Boolean,
        layout: Stereo3DLayout? = null,
    ): CinemaSessionState = update { state ->
        if (enabled) {
            val desiredLayout = layout?.takeIf { it.is3d }
                ?: state.aspectRatio.stereoLayout.takeIf { it.is3d }
                ?: Stereo3DLayout.SIDE_BY_SIDE
            state.copy(
                aspectRatio = desiredLayout.aspectRatio,
                stereo3dEnabled = true,
                last2dAspectRatio = if (state.aspectRatio.isStereo3d) {
                    state.last2dAspectRatio
                } else {
                    state.aspectRatio
                },
            )
        } else {
            val restore = state.last2dAspectRatio.takeIf { !it.isStereo3d }
                ?: CinemaAspectRatio.STANDARD_16_9
            state.copy(
                aspectRatio = restore,
                stereo3dEnabled = false,
                last2dAspectRatio = restore,
            )
        }
    }

    fun setStereoLayout(layout: Stereo3DLayout): CinemaSessionState =
        if (layout.is3d) setStereo3dEnabled(true, layout) else setStereo3dEnabled(false)

    fun setCurvatureDeg(deg: Float): CinemaSessionState = update { state ->
        state.copy(curvatureDeg = CurvedScreenCalculator.clampCurvatureDeg(deg))
    }

    fun setSeatDistanceMeters(meters: Float): CinemaSessionState = update { state ->
        state.copy(seatDistanceMeters = CurvedScreenCalculator.clampSeatDistanceMeters(meters))
    }

    fun setVirtualScreenSizeInches(inches: Float): CinemaSessionState = update { state ->
        state.copy(screenSizeInches = CurvedScreenCalculator.clampVirtualDiagonalInches(inches))
    }

    /** Snaps the virtual diagonal so the screen fills the comfortable FOV at the current seat. */
    fun autoFitScreenToSeat(
        fovFraction: Float = CurvedScreenCalculator.COMFORT_FOV_FRACTION,
    ): CinemaSessionState = update { state ->
        val fit = CurvedScreenCalculator.maxVirtualDiagonalForSeat(
            seatDistanceMeters = state.seatDistanceMeters,
            aspectRatio = state.aspectRatio,
            curvatureDeg = state.curvatureDeg,
            fovFraction = fovFraction,
        )
        state.copy(screenSizeInches = fit)
    }

    /** Moves the seat to the comfortable viewing distance for the current screen. */
    fun autoFitSeatDistance(
        fovFraction: Float = CurvedScreenCalculator.COMFORT_FOV_FRACTION,
    ): CinemaSessionState = update { state ->
        val seat = CurvedScreenCalculator.recommendedSeatDistanceMeters(
            virtualDiagonalInches = state.screenSizeInches,
            aspectRatio = state.aspectRatio,
            curvatureDeg = state.curvatureDeg,
            fovFraction = fovFraction,
        )
        state.copy(seatDistanceMeters = seat)
    }

    // ── Theater environment & electrochromic dimming ─────────────────────────

    fun setEnvironment(environment: TheaterEnvironment): CinemaSessionState {
        lastAmbientSamples = environment.ambientRim
        val sampledAt = nowMillis()
        return updateWithDimming { state ->
            state.copy(
                environment = environment,
                ambientLux = environment.ambientLux,
                backlight = if (state.ambientGlowEnabled) {
                    AmbientBacklightFrame.tuned(
                        samples = lastAmbientSamples,
                        intensity = lastAmbientIntensity,
                        sampledAtMillis = sampledAt,
                    )
                } else {
                    AmbientBacklightFrame.off(sampledAt)
                },
            )
        }
    }

    /** Enabling auto always drives the film to Level-5 Cinema Blackout. */
    fun setAutoDimming(enabled: Boolean): CinemaSessionState = updateWithDimming { state ->
        if (enabled) {
            state.copy(autoDimming = true, dimmingLevel = CINEMA_AUTO_DIMMING_LEVEL)
        } else {
            state.copy(autoDimming = false)
        }
    }

    /** Manual level selection leaves auto mode and clamps to 0..5. */
    fun setDimmingLevel(level: Int): CinemaSessionState = updateWithDimming { state ->
        state.copy(
            autoDimming = false,
            dimmingLevel = level.coerceIn(0, MAX_DIMMING_LEVEL),
        )
    }

    /** Feeds a lux reading from the ambient light sensor; auto cinema stays at Level 5. */
    fun onAmbientLuxChanged(lux: Float): CinemaSessionState {
        val clampedLux = if (lux.isNaN() || lux < 0f) 0f else lux.coerceAtMost(200_000f)
        return updateWithDimming { state ->
            if (state.autoDimming) {
                state.copy(ambientLux = clampedLux, dimmingLevel = CINEMA_AUTO_DIMMING_LEVEL)
            } else {
                state.copy(ambientLux = clampedLux)
            }
        }
    }

    // ── Reactive ambient backlight sampling ──────────────────────────────────

    fun setAmbientGlowEnabled(enabled: Boolean): CinemaSessionState {
        val sampledAt = nowMillis()
        return update { state ->
            state.copy(
                ambientGlowEnabled = enabled,
                backlight = if (enabled) {
                    AmbientBacklightFrame.tuned(
                        samples = lastAmbientSamples,
                        intensity = lastAmbientIntensity,
                        sampledAtMillis = sampledAt,
                    )
                } else {
                    AmbientBacklightFrame.off(sampledAt)
                },
            )
        }
    }

    fun sampleAmbientBacklight(
        samples: AmbientRimSamples,
        sampledAtMillis: Long = nowMillis(),
    ): CinemaSessionState = sampleAmbientBacklight(samples, lastAmbientIntensity, sampledAtMillis)

    fun sampleAmbientBacklight(
        samples: AmbientRimSamples,
        intensity: Float,
        sampledAtMillis: Long = nowMillis(),
    ): CinemaSessionState {
        val safeIntensity = if (intensity.isNaN()) 0f else intensity.coerceIn(0f, 1f)
        lastAmbientSamples = samples.sanitized()
        lastAmbientIntensity = safeIntensity
        return update { state ->
            state.copy(
                backlight = if (state.ambientGlowEnabled) {
                    AmbientBacklightFrame.tuned(
                        samples = lastAmbientSamples,
                        intensity = safeIntensity,
                        sampledAtMillis = sampledAtMillis,
                    )
                } else {
                    AmbientBacklightFrame.off(sampledAtMillis)
                },
            )
        }
    }

    fun sampleAmbientBacklight(
        top: RgbColor,
        bottom: RgbColor,
        left: RgbColor,
        right: RgbColor,
        intensity: Float = DEFAULT_AMBIENT_INTENSITY,
        sampledAtMillis: Long = nowMillis(),
    ): CinemaSessionState = sampleAmbientBacklight(
        samples = AmbientRimSamples(top = top, bottom = bottom, left = left, right = right),
        intensity = intensity,
        sampledAtMillis = sampledAtMillis,
    )

    fun clearAmbientBacklight(sampledAtMillis: Long = nowMillis()): CinemaSessionState = update { state ->
        state.copy(backlight = AmbientBacklightFrame.off(sampledAtMillis))
    }

    // ── Subtitles & Bose spatial audio ───────────────────────────────────────

    fun setSubtitlesEnabled(enabled: Boolean): CinemaSessionState = update { state ->
        state.copy(subtitlesEnabled = enabled)
    }

    fun toggleSubtitles(): CinemaSessionState = update { state ->
        state.copy(subtitlesEnabled = !state.subtitlesEnabled)
    }

    fun setSpatialAudioStrength(strength: Float): CinemaSessionState = update { state ->
        val safeStrength = if (strength.isNaN()) 1f else strength.coerceIn(0.5f, 1.5f)
        state.copy(spatialAudioStrength = safeStrength)
    }

    // ── Source presets ───────────────────────────────────────────────────────

    fun applySourcePreset(preset: CinemaSourcePreset): CinemaSessionState {
        val chapters = MediaChapter.chaptersFor(preset)
        val environment = preset.defaultEnvironment
        lastAmbientSamples = environment.ambientRim
        lastAmbientIntensity = DEFAULT_AMBIENT_INTENSITY
        val sampledAt = nowMillis()
        return updateWithDimming { state ->
            val aspect = preset.defaultAspectRatio
            state.copy(
                title = preset.defaultTitle,
                sourcePreset = preset,
                isPlaying = false,
                positionSec = 0.0,
                durationSec = chapters.lastOrNull()?.endSeconds ?: MediaChapter.DEFAULT_DURATION_SEC,
                aspectRatio = aspect,
                last2dAspectRatio = if (aspect.isStereo3d) state.last2dAspectRatio else aspect,
                stereo3dEnabled = aspect.isStereo3d,
                curvatureDeg = CurvedScreenCalculator.clampCurvatureDeg(preset.defaultCurvatureDeg),
                seatDistanceMeters = CurvedScreenCalculator.clampSeatDistanceMeters(preset.defaultSeatDistanceMeters),
                screenSizeInches = CurvedScreenCalculator.clampVirtualDiagonalInches(preset.defaultVirtualDiagonalInches),
                environment = environment,
                ambientLux = environment.ambientLux,
                autoDimming = true,
                dimmingLevel = CINEMA_AUTO_DIMMING_LEVEL,
                ambientGlowEnabled = true,
                backlight = AmbientBacklightFrame.tuned(
                    samples = environment.ambientRim,
                    intensity = DEFAULT_AMBIENT_INTENSITY,
                    sampledAtMillis = sampledAt,
                ),
                chapters = chapters,
                currentChapterIndex = 0,
            )
        }
    }

    /** Jumps to the tuned IMAX Cinema baseline: 42° curve, 21:9, blackout and Level 5. */
    fun applyImaxPreset(): CinemaSessionState {
        val environment = TheaterEnvironment.BLACKOUT_VOID
        lastAmbientSamples = environment.ambientRim
        lastAmbientIntensity = DEFAULT_AMBIENT_INTENSITY
        val sampledAt = nowMillis()
        return updateWithDimming { state ->
            state.copy(
                aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
                stereo3dEnabled = false,
                last2dAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
                curvatureDeg = 42f,
                seatDistanceMeters = 3.2f,
                screenSizeInches = 140f,
                environment = environment,
                ambientLux = environment.ambientLux,
                autoDimming = true,
                dimmingLevel = CINEMA_AUTO_DIMMING_LEVEL,
                ambientGlowEnabled = true,
                backlight = AmbientBacklightFrame.tuned(
                    samples = environment.ambientRim,
                    intensity = DEFAULT_AMBIENT_INTENSITY,
                    sampledAtMillis = sampledAt,
                ),
            )
        }
    }

    // ── Internal state plumbing ──────────────────────────────────────────────

    private fun update(transform: (CinemaSessionState) -> CinemaSessionState): CinemaSessionState {
        val next = recompute(transform(_state.value))
        _state.value = next
        onStateChanged(next)
        return next
    }

    private fun updateWithDimming(
        transform: (CinemaSessionState) -> CinemaSessionState,
    ): CinemaSessionState {
        val before = _state.value
        val next = update(transform)
        if (next.dimmingLevel != before.dimmingLevel || next.autoDimming != before.autoDimming) {
            onDimmingChanged(next.dimmingLevel, next.autoDimming)
        }
        return next
    }

    private fun recompute(
        base: CinemaSessionState,
        bumpRevision: Boolean = true,
        updatedAt: Long = nowMillis(),
    ): CinemaSessionState {
        val curvature = CurvedScreenCalculator.clampCurvatureDeg(base.curvatureDeg)
        val seat = CurvedScreenCalculator.clampSeatDistanceMeters(base.seatDistanceMeters)
        val inches = CurvedScreenCalculator.clampVirtualDiagonalInches(base.screenSizeInches)
        val geometry = CurvedScreenCalculator.computeGeometry(
            aspectRatio = base.aspectRatio,
            virtualDiagonalInches = inches,
            curvatureDeg = curvature,
            seatDistanceMeters = seat,
        )
        val subtitle = CurvedScreenCalculator.subtitlePlacement(
            geometry = geometry,
            enabled = base.subtitlesEnabled,
        )
        val strength = if (base.spatialAudioStrength.isNaN()) {
            1f
        } else {
            base.spatialAudioStrength.coerceIn(0.5f, 1.5f)
        }
        val speakers = BoseSpeakerMatrix.withStrength(
            layout = BoseSpeakerMatrix.layout(seat, geometry.widthMeters),
            strength = strength,
        )
        val duration = if (base.durationSec.isNaN()) 0.0 else base.durationSec.coerceAtLeast(0.0)
        val position = if (base.positionSec.isNaN()) {
            0.0
        } else {
            base.positionSec.coerceIn(0.0, duration)
        }
        val autoDimming = base.autoDimming
        val dimmingLevel = if (autoDimming) {
            CINEMA_AUTO_DIMMING_LEVEL
        } else {
            base.dimmingLevel.coerceIn(0, MAX_DIMMING_LEVEL)
        }
        return base.copy(
            curvatureDeg = curvature,
            seatDistanceMeters = seat,
            screenSizeInches = inches,
            positionSec = position,
            durationSec = duration,
            spatialAudioStrength = strength,
            autoDimming = autoDimming,
            dimmingLevel = dimmingLevel,
            screenGeometry = geometry,
            subtitlePlacement = subtitle,
            speakers = speakers,
            currentChapterIndex = MediaChapter.indexFor(base.chapters, position),
            revision = if (bumpRevision) base.revision + 1L else base.revision,
            updatedAtMillis = if (updatedAt < 0L) 0L else updatedAt,
        )
    }

    companion object {
        const val CINEMA_AUTO_DIMMING_LEVEL: Int = 5
        const val MAX_DIMMING_LEVEL: Int = 5
        const val DEFAULT_AMBIENT_INTENSITY: Float = 0.68f
        const val SUBTITLE_DEPTH_POP_METERS: Float = 0.3f
    }
}
