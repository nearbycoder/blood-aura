package com.bloodaura.workspace.ui

import androidx.compose.ui.graphics.vector.ImageVector
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.ui.AuraIcons

val AuraMode.shortLabel: String
    get() = when (this) {
        AuraMode.COMMAND_CENTER -> "Work"
        AuraMode.IMAX_CINEMA -> "Watch"
        AuraMode.HYPER_GAMING -> "Play"
        AuraMode.FOCUS_POD -> "Focus"
        AuraMode.SPATIAL_PARTY -> "Mix"
    }

val AuraMode.icon: ImageVector
    get() = when (this) {
        AuraMode.COMMAND_CENTER -> AuraIcons.Work
        AuraMode.IMAX_CINEMA -> AuraIcons.Cinema
        AuraMode.HYPER_GAMING -> AuraIcons.Game
        AuraMode.FOCUS_POD -> AuraIcons.Focus
        AuraMode.SPATIAL_PARTY -> AuraIcons.Mix
    }

val WindowKind.icon: ImageVector
    get() = when (this) {
        WindowKind.ANDROID_APP -> AuraIcons.AppWindow
        WindowKind.WEB_PANEL -> AuraIcons.Globe
        WindowKind.DP_IN_STREAM -> AuraIcons.Cable
        WindowKind.BLOOD_XR_WORLD -> AuraIcons.World
        WindowKind.MEDIA_PLAYER -> AuraIcons.Play
    }

/** Window titles as people read them; the voice agent keeps matching the original title. */
val SpatialWindow.displayTitle: String
    get() = if (kind == WindowKind.DP_IN_STREAM) title.substringAfter("DP-In · ", "").ifBlank { "USB-C input" } else title

val AnchorMode.plainLabel: String
    get() = when (this) {
        AnchorMode.WORLD_6DOF -> "In the room"
        AnchorMode.BODY_FOLLOW -> "Follows me"
        AnchorMode.HEAD_HUD -> "On the lens"
    }

fun dimmingName(level: Int): String = when (level.coerceIn(0, 5)) {
    0 -> "Clear"
    1 -> "Light"
    2 -> "Soft"
    3 -> "Medium"
    4 -> "Dark"
    else -> "Blackout"
}

/** "3 open", "3 open, 1 parked", or an invitation when nothing is open. */
fun openSummary(state: AuraWorkspaceState): String {
    val total = state.windows.size
    val parked = state.windows.count { it.minimized }
    return when {
        total == 0 -> "Nothing open yet"
        parked == 0 -> "$total open"
        else -> "$total open, $parked parked"
    }
}

/** Shows `github.com` for `https://www.github.com/login`. */
fun siteName(url: String): String = url
    .substringAfter("://")
    .substringBefore('/')
    .removePrefix("www.")
    .ifBlank { url }

data class Feedback(val message: String, val problem: Boolean)

/**
 * What to tell someone after a command. Most changes are visible the moment
 * they happen, so success stays quiet unless there is nothing to see.
 */
fun feedbackFor(command: AuraCommand, result: AuraCommandResult): Feedback? = when {
    !result.success -> Feedback(result.summary, problem = true)
    command is OpenAppCommand && "app launch unavailable" in result.summary ->
        Feedback("That app didn’t open. It may not be installed.", problem = true)
    command is SaveWorkspaceSnapshotCommand -> Feedback("Saved “${command.snapshotName.trim()}”", problem = false)
    command is LoadWorkspaceSnapshotCommand -> Feedback("Opened “${command.snapshotName.trim()}”", problem = false)
    command is RecenterSpaceCommand -> Feedback("Everything is back in front of you", problem = false)
    else -> null
}
