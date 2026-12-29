package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import java.util.Locale

/**
 * Compresses the live [AuraWorkspaceState] into a compact, model-readable summary
 * injected into the OpenAI system prompt before every voice turn. Keeps token
 * usage tiny while giving the spatial agent accurate window ids, poses, modes and
 * hardware values to act on.
 */
object WorkspaceSummaryFormatter {

    /** Large rooms keep the most actionable panels in the prompt and count the rest. */
    private const val MAX_SUMMARY_WINDOWS = 12
    private const val MAX_SAVED_NAMES = 12

    fun summarize(state: AuraWorkspaceState): String = buildString {
        append("mode=").append(state.mode.wire).append(" (").append(state.mode.label).append(")")
        append("; layout=").append(state.layout.wire)
        append("; layoutRadius=").append(fmt(state.layoutRadiusMeters)).append("m")
        append("; curvature=").append(fmt(state.layoutCurvatureDeg)).append("deg\n")

        append("hardware: dimming=").append(state.hardware.dimmingLevel)
        append(" (").append(state.hardware.dimmingLabel).append(")")
        append(", autoDimming=").append(state.hardware.autoDimming)
        append(", refreshHz=").append(state.hardware.refreshRateHz)
        append(", brightness=").append(state.hardware.brightnessPercent).append("%")
        append(", dpInConnected=").append(state.hardware.dpInConnected).append('\n')

        append("audio: volume=").append(state.audio.volumePercent).append("%")
        append(", muted=").append(state.audio.muted)
        append(", eq=").append(state.audio.eqPreset.wire)
        append(", spatialAnchor=").append(state.audio.spatialAnchorAudio).append('\n')

        append("media: playing=").append(state.media.isPlaying)
        append(", subtitles=").append(state.media.subtitlesEnabled)
        append(", ambientGlow=").append(state.media.ambientGlowEnabled)
        state.media.nowPlayingTitle?.let { append(", nowPlaying=").append(quote(it)) }
        append('\n')

        append("theme: preset=").append(state.theme.id.wire)
        append(", borderGlow=").append(fmt(state.theme.borderGlow))
        append(", panelOpacity=").append(fmt(state.theme.panelOpacity)).append('\n')

        append("xrScene: activeWorld=").append(state.activeWorldId ?: "none")
        append(", backdrop=").append(state.xrScene.backdrop.wire)
        append(", accent=").append(state.xrScene.accentColorHex)
        append(", gridIntensity=").append(fmt(state.xrScene.gridIntensity))
        append(", particles=").append(state.xrScene.ambientParticles).append('\n')

        append("voice: voiceId=").append(field(state.voice.voiceId))
        append(", language=").append(field(state.voice.language))
        append(", rate=").append(fmt(state.voice.speechRate))
        append(", captions=").append(state.voice.spatialCaptions)
        state.voiceClone?.let { vc ->
            append(", cloneSession=").append(field(vc.voiceName))
                .append('/').append(field(vc.language))
        }
        append('\n')

        append("gaming: dpIn=").append(state.gaming.dpInEnabled)
        append(", lowLatency=").append(state.gaming.lowLatencyMode)
        append(", fpsOverlay=").append(state.gaming.fpsOverlay)
        append(", crosshair=").append(state.gaming.crosshairHud).append('\n')

        append("input: raysVisible=").append(state.input.raysVisible)
        append(", palmMenuHand=").append(state.input.palmMenuHand.wire)
        append(", puckMode=").append(state.input.puckTouchpadMode.wire).append('\n')

        append("focusedWindowId=").append(field(state.focusedWindowId ?: "none"))
        append("; pinned=").append(state.pinnedWindowCount)
        append("; resident=").append(state.residentWindowCount)
        append("; hibernated=").append(state.hibernatedWindowCount).append('\n')

        append("windows(").append(state.windows.size).append("):")
        if (state.windows.isEmpty()) {
            append(" none")
        } else {
            val shown = prioritizedWindows(state)
            shown.forEach { w ->
                append("\n  - id=").append(field(w.id))
                append(" title=").append(quote(w.title))
                append(" kind=").append(w.kind.wire)
                append(" target=").append(field(safeTarget(w)))
                append(" slot=").append(field(w.slotLabel))
                append(" focused=").append(w.focused)
                append(" pinned=").append(w.pinned)
                append(" anchor=").append(w.anchorMode.wire)
                append(" minimized=").append(w.minimized)
                append(" lod=").append(w.lod.name.lowercase())
                append(" pose=(").append(fmt(w.pose.x)).append(',').append(fmt(w.pose.y)).append(',').append(fmt(w.pose.z)).append("m")
                append(" scale=").append(fmt(w.pose.scale)).append(" curve=").append(fmt(w.pose.curveDeg)).append("deg)")
            }
            val omitted = state.windows.size - shown.size
            if (omitted > 0) {
                append("\n  - ... +").append(omitted)
                    .append(" more windows omitted (focused, pinned and live shown first; call list_open_windows for all ids)")
            }
        }
        if (state.snapshotNames.isNotEmpty()) {
            append("\nsavedSnapshots: ").append(
                state.snapshotNames.joinToString(", ", limit = MAX_SAVED_NAMES, truncated = "… more saved") { field(it) },
            )
        }
        append("\nstateRevision=").append(state.revision)
    }

    /**
     * Keeps prompt size bounded for large rooms without dropping the panels the
     * agent is most likely to act on. Order inside each priority band stays stable.
     */
    private fun prioritizedWindows(state: AuraWorkspaceState): List<SpatialWindow> {
        if (state.windows.size <= MAX_SUMMARY_WINDOWS) return state.windows
        val focusedId = state.focusedWindowId ?: state.windows.firstOrNull { it.focused }?.id
        val selected = ArrayList<SpatialWindow>(MAX_SUMMARY_WINDOWS)
        // At most four linear passes, with no room-sized intermediate arrays.
        for (priority in 0..3) {
            for (window in state.windows) {
                val band = when {
                    window.id == focusedId || window.focused -> 0
                    window.pinned -> 1
                    !window.hibernated && !window.minimized -> 2
                    else -> 3
                }
                if (band != priority) continue
                selected += window
                if (selected.size == MAX_SUMMARY_WINDOWS) return selected
            }
        }
        return selected
    }

    private fun safeTarget(window: SpatialWindow): String {
        val target = window.target.trim()
        if (window.kind == WindowKind.MEDIA_PLAYER && !target.contains("://")) return "media"
        if (window.kind != WindowKind.WEB_PANEL && !target.contains("://")) return target.take(128)
        // Omit user info, paths, fragments and query strings from the model context.
        return target.substringAfter("://").substringBefore('/').substringBefore('?')
            .substringBefore('#').substringAfterLast('@').take(128)
    }

    private fun fmt(value: Float): String =
        if (value == value.toInt().toFloat()) value.toInt().toString()
        else "%.2f".format(Locale.ROOT, value)

    private fun field(text: String): String = buildString {
        for (ch in text.take(128)) {
            append(when {
                ch.isISOControl() || ch == '\u2028' || ch == '\u2029' -> ' '
                ch == '<' -> '‹'
                ch == '>' -> '›'
                ch == '"' -> '\''
                else -> ch
            })
        }
        if (text.length > length) {
            if (last().isHighSurrogate()) deleteCharAt(lastIndex)
            append('…')
        }
    }

    private fun quote(text: String): String = "\"${field(text)}\""
}
