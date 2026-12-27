package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraWorkspaceState

/**
 * Compresses the live [AuraWorkspaceState] into a compact, model-readable summary
 * injected into the OpenAI system prompt before every voice turn. Keeps token
 * usage tiny while giving the spatial agent accurate window ids, poses, modes and
 * hardware values to act on.
 */
object WorkspaceSummaryFormatter {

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

        append("voice: voiceId=").append(state.voice.voiceId)
        append(", language=").append(state.voice.language)
        append(", rate=").append(fmt(state.voice.speechRate))
        append(", captions=").append(state.voice.spatialCaptions)
        if (state.voiceClone != null) {
            append(", cloneSession=").append(state.voiceClone.voiceName)
                .append('/').append(state.voiceClone.language)
        }
        append('\n')

        append("gaming: dpIn=").append(state.gaming.dpInEnabled)
        append(", lowLatency=").append(state.gaming.lowLatencyMode)
        append(", fpsOverlay=").append(state.gaming.fpsOverlay)
        append(", crosshair=").append(state.gaming.crosshairHud).append('\n')

        append("input: raysVisible=").append(state.input.raysVisible)
        append(", palmMenuHand=").append(state.input.palmMenuHand.wire)
        append(", puckMode=").append(state.input.puckTouchpadMode.wire).append('\n')

        append("focusedWindowId=").append(state.focusedWindowId ?: "none")
        append("; pinned=").append(state.pinnedWindowCount)
        append("; resident=").append(state.residentWindowCount)
        append("; hibernated=").append(state.hibernatedWindowCount).append('\n')

        append("windows(").append(state.windows.size).append("):")
        if (state.windows.isEmpty()) {
            append(" none")
        } else {
            state.windows.forEach { w ->
                append("\n  - id=").append(w.id)
                append(" title=").append(quote(w.title))
                append(" kind=").append(w.kind.wire)
                append(" target=").append(w.target)
                append(" slot=").append(w.slotLabel)
                append(" focused=").append(w.focused)
                append(" pinned=").append(w.pinned)
                append(" anchor=").append(w.anchorMode.wire)
                append(" minimized=").append(w.minimized)
                append(" lod=").append(w.lod.name.lowercase())
                append(" pose=(").append(fmt(w.pose.x)).append(',').append(fmt(w.pose.y)).append(',').append(fmt(w.pose.z)).append("m")
                append(" scale=").append(fmt(w.pose.scale)).append(" curve=").append(fmt(w.pose.curveDeg)).append("deg)")
            }
        }
        if (state.snapshotNames.isNotEmpty()) {
            append("\nsavedSnapshots: ").append(state.snapshotNames.joinToString(", "))
        }
        append("\nstateRevision=").append(state.revision)
    }

    private fun fmt(value: Float): String =
        if (value == value.toInt().toFloat()) value.toInt().toString() else "%.2f".format(value)

    private fun quote(text: String): String = "\"${text.replace("\"", "'")}\""
}
