package com.bloodaura.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WebAppCatalog
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.accentColor
import com.bloodaura.workspace.ui.theme.primaryColor

/** One installed Android app surfaced by the launcher drawer. */
data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val category: String = "Android Apps",
    val glyph: String = "▣",
)

object AuraLauncherDefaults {
    /** Curated fallback catalog; the app replaces this with PackageManager results. */
    val installedApps: List<InstalledAppInfo> = listOf(
        InstalledAppInfo("com.android.chrome", "Chrome", "Browser", "◎"),
        InstalledAppInfo("com.google.android.youtube", "YouTube", "Media", "▶"),
        InstalledAppInfo("com.google.android.apps.youtube.music", "YouTube Music", "Media", "♫"),
        InstalledAppInfo("com.spotify.music", "Spotify", "Media", "♫"),
        InstalledAppInfo("com.netflix.mediaclient", "Netflix", "Cinema", "▶"),
        InstalledAppInfo("com.google.android.gm", "Gmail", "Productivity", "✉"),
        InstalledAppInfo("com.google.android.apps.docs", "Drive", "Productivity", "▤"),
        InstalledAppInfo("com.google.android.calendar", "Calendar", "Productivity", "▦"),
        InstalledAppInfo("com.google.android.apps.maps", "Maps", "Productivity", "◈"),
        InstalledAppInfo("com.google.android.apps.photos", "Photos", "Media", "◉"),
        InstalledAppInfo("com.google.android.apps.messaging", "Messages", "Social", "✉"),
        InstalledAppInfo("com.discord", "Discord", "Social", "◉"),
        InstalledAppInfo("com.slack", "Slack", "Productivity", "▤"),
        InstalledAppInfo("com.android.camera", "Camera", "Utility", "◎"),
        InstalledAppInfo("com.android.settings", "Settings", "System", "⚙"),
        InstalledAppInfo("com.android.deskclock", "Clock", "Utility", "◷"),
    )
}

data class LauncherAction(val label: String, val command: AuraCommand)

data class LauncherItem(
    val title: String,
    val subtitle: String,
    val glyph: String,
    val accent: Color,
    val primary: AuraCommand,
    val badge: String? = null,
    val secondary: LauncherAction? = null,
)

enum class LauncherTab(val label: String, val glyph: String) {
    APPS("ANDROID APPS", "▣"),
    BLOOD_XR("BLOOD XR", "◈"),
    CINEMA("CINEMA", "▶"),
    GAMING("GAMING & DP-IN", "⚡"),
}

/**
 * Slide-over launcher drawer with installed Android apps, launchable Blood XR
 * worlds, cinema apps and gaming / USB-C DP-In quick launch.
 */
@Composable
fun AppLauncherDrawer(
    state: AuraWorkspaceState,
    installedApps: List<InstalledAppInfo>,
    onDismiss: () -> Unit,
    onCommand: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    var selectedTab by remember { mutableStateOf(LauncherTab.APPS) }
    var query by remember { mutableStateOf("") }

    val items = remember(selectedTab, installedApps, state.activeWorldId) {
        buildLauncherItems(selectedTab, installedApps)
    }
    val filtered = remember(items, query) {
        if (query.isBlank()) items else items.filter {
            it.title.contains(query.trim(), ignoreCase = true) ||
                it.subtitle.contains(query.trim(), ignoreCase = true) ||
                (it.badge?.contains(query.trim(), ignoreCase = true) == true)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f)),
    ) {
        // Scrim: tap outside the drawer to dismiss.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onDismiss),
        )
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.End,
        ) {
            AuraGlassSurface(
                modifier = Modifier
                    .width(460.dp)
                    .fillMaxHeight()
                    .padding(8.dp),
                accent = primary,
                glow = state.theme.borderGlow,
                opacity = 1f,
                shape = RoundedCornerShape(24.dp),
            ) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "BLOOD AURA LAUNCHER",
                                style = MaterialTheme.typography.labelLarge,
                                color = primary,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Unlimited panels · ${state.windows.size} open · ${state.windows.count { it.lod.name == "HIBERNATED" }} hibernated",
                                style = MaterialTheme.typography.labelSmall,
                                color = AuraPalette.TextMuted,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(9.dp))
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("✕", color = AuraPalette.TextSecondary, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    Spacer(Modifier.height(12.dp))

                    // Search field
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraPalette.GlassTint.copy(alpha = 0.6f))
                            .border(1.dp, AuraPalette.Hairline.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = "Search apps, worlds, games…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AuraPalette.TextMuted,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = AuraPalette.TextPrimary,
                                fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                            ),
                            cursorBrush = SolidColor(primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(10.dp))

                    // Tabs
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LauncherTab.entries.forEach { tab ->
                            val selected = tab == selectedTab
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selected) primary.copy(alpha = 0.16f) else Color.Transparent)
                                    .border(
                                        1.dp,
                                        if (selected) primary.copy(alpha = 0.9f) else AuraPalette.Hairline,
                                        RoundedCornerShape(999.dp),
                                    )
                                    .clickable {
                                        selectedTab = tab
                                        query = ""
                                    }
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "${tab.glyph} ${tab.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))

                    if (filtered.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = "No matches for \"$query\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AuraPalette.TextMuted,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = PaddingValues(bottom = 12.dp),
                        ) {
                            items(filtered, key = { it.title + "|" + it.subtitle }) { item ->
                                LauncherRow(
                                    item = item,
                                    onPrimary = {
                                        onCommand(item.primary)
                                        onDismiss()
                                    },
                                    onSecondary = { action ->
                                        onCommand(action.command)
                                        onDismiss()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LauncherRow(
    item: LauncherItem,
    onPrimary: () -> Unit,
    onSecondary: (LauncherAction) -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AuraPalette.GlassTint.copy(alpha = 0.42f))
            .border(1.dp, item.accent.copy(alpha = 0.45f), shape)
            .clickable(onClick = onPrimary)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(item.accent.copy(alpha = 0.14f))
                .border(1.dp, item.accent.copy(alpha = 0.8f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = item.glyph, color = item.accent, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = AuraPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                item.badge?.let { badge ->
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = item.accent,
                    )
                }
            }
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AuraPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        item.secondary?.let { secondary ->
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .border(1.dp, item.accent.copy(alpha = 0.8f), RoundedCornerShape(999.dp))
                    .clickable { onSecondary(secondary) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    text = secondary.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = item.accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun buildLauncherItems(
    tab: LauncherTab,
    installedApps: List<InstalledAppInfo>,
): List<LauncherItem> {
    val crimson = AuraPalette.Crimson
    val cyan = AuraPalette.PrismCyan
    val amber = AuraPalette.Amber
    val violet = AuraPalette.Violet
    val green = AuraPalette.Success
    return when (tab) {
        LauncherTab.APPS -> buildList {
            installedApps.forEach { app ->
                add(
                    LauncherItem(
                        title = app.label,
                        subtitle = app.packageName,
                        glyph = app.glyph,
                        accent = crimson,
                        badge = app.category.uppercase(),
                        primary = OpenAppCommand(target = app.packageName, kind = WindowKind.ANDROID_APP),
                    ),
                )
            }
            WebAppCatalog.ENTRIES.forEach { web ->
                add(
                    LauncherItem(
                        title = web.label,
                        subtitle = web.url,
                        glyph = "◎",
                        accent = cyan,
                        badge = "WEB · ${web.category.uppercase()}",
                        primary = OpenAppCommand(target = web.url, kind = WindowKind.WEB_PANEL),
                    ),
                )
            }
        }

        LauncherTab.BLOOD_XR -> BloodXrCatalog.WORLDS.map { world ->
            LauncherItem(
                title = world.title,
                subtitle = world.subtitle,
                glyph = "◈",
                accent = Color(com.bloodaura.core.protocol.AuraThemePreset.hexToArgb(world.accentHex)),
                badge = world.category.uppercase(),
                primary = LaunchBloodXrWorldCommand(worldId = world.id, immersive = false),
                secondary = LauncherAction("FULL SPACE", LaunchBloodXrWorldCommand(worldId = world.id, immersive = true)),
            )
        } + LauncherItem(
            title = "Aura Hub · Orbital Deck",
            subtitle = "Launch hub in bounded spatial container with live mutator",
            glyph = "✦",
            accent = crimson,
            badge = "HUB",
            primary = LaunchBloodXrWorldCommand(worldId = "aura-hub", immersive = false),
        )

        LauncherTab.CINEMA -> buildList {
            add(
                LauncherItem(
                    title = "Media Player",
                    subtitle = "Local / spatial cinema library with subtitles",
                    glyph = "▶",
                    accent = crimson,
                    badge = "NATIVE",
                    primary = OpenAppCommand(target = "media:cinema", kind = WindowKind.MEDIA_PLAYER),
                ),
            )
            add(
                LauncherItem(
                    title = "IMAX Cinema Mode",
                    subtitle = "42° curved theater · dimming 5 · Bose cinema_bass",
                    glyph = "▰",
                    accent = amber,
                    badge = "MODE",
                    primary = SwitchModeCommand(AuraMode.IMAX_CINEMA),
                ),
            )
            WebAppCatalog.ENTRIES.filter { it.category == "Cinema" || it.category == "Media" }.forEach { web ->
                add(
                    LauncherItem(
                        title = web.label,
                        subtitle = web.url,
                        glyph = "▶",
                        accent = amber,
                        badge = "WEB · CINEMA",
                        primary = OpenAppCommand(target = web.url, kind = WindowKind.WEB_PANEL),
                    ),
                )
            }
        }

        LauncherTab.GAMING -> buildList {
            add(
                LauncherItem(
                    title = "USB-C DP-In Passthrough",
                    subtitle = "Steam Deck, Switch 2, PS5 or laptop · 120Hz low-latency",
                    glyph = "⚡",
                    accent = green,
                    badge = "DP-IN",
                    primary = OpenAppCommand(target = "dp_in", kind = WindowKind.DP_IN_STREAM),
                ),
            )
            add(
                LauncherItem(
                    title = "Hyper Gaming Mode",
                    subtitle = "120Hz lock · dimming 4 · gaming_footsteps EQ",
                    glyph = "◈",
                    accent = green,
                    badge = "MODE",
                    primary = SwitchModeCommand(AuraMode.HYPER_GAMING),
                ),
            )
            add(
                LauncherItem(
                    title = "Enable Low-Latency X1S",
                    subtitle = "3ms motion-to-photon · 8ms DP-In budget · FPS overlay",
                    glyph = "◎",
                    accent = cyan,
                    badge = "PROFILE",
                    primary = GamingProfileCommand(
                        dpInEnabled = true,
                        lowLatencyMode = true,
                        fpsOverlay = true,
                    ),
                ),
            )
            WebAppCatalog.ENTRIES.filter { it.category == "Gaming" }.forEach { web ->
                add(
                    LauncherItem(
                        title = web.label,
                        subtitle = web.url,
                        glyph = "▶",
                        accent = violet,
                        badge = "CLOUD · GAMING",
                        primary = OpenAppCommand(target = web.url, kind = WindowKind.WEB_PANEL),
                    ),
                )
            }
            BloodXrCatalog.WORLDS.filter { it.category == "game" || it.category == "party" }.forEach { world ->
                add(
                    LauncherItem(
                        title = world.title,
                        subtitle = world.subtitle,
                        glyph = "◈",
                        accent = Color(com.bloodaura.core.protocol.AuraThemePreset.hexToArgb(world.accentHex)),
                        badge = "BLOOD XR · ${world.category.uppercase()}",
                        primary = LaunchBloodXrWorldCommand(worldId = world.id, immersive = false),
                        secondary = LauncherAction("FULL SPACE", LaunchBloodXrWorldCommand(worldId = world.id, immersive = true)),
                    ),
                )
            }
        }
    }
}
