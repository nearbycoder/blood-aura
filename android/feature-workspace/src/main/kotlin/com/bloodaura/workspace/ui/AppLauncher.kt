package com.bloodaura.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.WebAppCatalog
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIconTile
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraSegmented
import com.bloodaura.ui.AuraTextField
import com.bloodaura.ui.AuraTileShape
import com.bloodaura.ui.auraClickable

/** One installed Android app surfaced by the launcher. */
data class InstalledAppInfo(val packageName: String, val label: String)

object AuraLauncherDefaults {
    /** Shown only when the device reports no launchable apps. */
    val installedApps: List<InstalledAppInfo> = listOf(
        InstalledAppInfo("com.android.chrome", "Chrome"),
        InstalledAppInfo("com.google.android.youtube", "YouTube"),
        InstalledAppInfo("com.google.android.apps.youtube.music", "YouTube Music"),
        InstalledAppInfo("com.spotify.music", "Spotify"),
        InstalledAppInfo("com.netflix.mediaclient", "Netflix"),
        InstalledAppInfo("com.google.android.gm", "Gmail"),
        InstalledAppInfo("com.google.android.apps.docs", "Drive"),
        InstalledAppInfo("com.google.android.calendar", "Calendar"),
        InstalledAppInfo("com.google.android.apps.maps", "Maps"),
        InstalledAppInfo("com.google.android.apps.photos", "Photos"),
        InstalledAppInfo("com.google.android.apps.messaging", "Messages"),
        InstalledAppInfo("com.discord", "Discord"),
        InstalledAppInfo("com.slack", "Slack"),
        InstalledAppInfo("com.android.settings", "Settings"),
        InstalledAppInfo("com.android.deskclock", "Clock"),
    )
}

enum class LauncherTab(val label: String) { APPS("Apps"), WEB("Web"), WORLDS("Worlds"), SCREENS("Players and inputs") }

data class LauncherItem(
    val id: String,
    val title: String,
    val detail: String,
    val tab: LauncherTab,
    val command: AuraCommand,
    val target: String,
)

fun launcherItems(installedApps: List<InstalledAppInfo>): List<LauncherItem> = buildList {
    installedApps.distinctBy { it.packageName }.forEach { app ->
        add(LauncherItem("app:${app.packageName}", app.label, "", LauncherTab.APPS, OpenAppCommand(app.packageName, WindowKind.ANDROID_APP), app.packageName))
    }
    WebAppCatalog.ENTRIES.forEach { web ->
        add(LauncherItem("web:${web.id}", web.label, siteName(web.url), LauncherTab.WEB, OpenAppCommand(web.url, WindowKind.WEB_PANEL), web.url))
    }
    BloodXrCatalog.WORLDS.forEach { world ->
        add(LauncherItem("world:${world.id}", world.title, world.subtitle, LauncherTab.WORLDS, LaunchBloodXrWorldCommand(world.id), world.id))
    }
    add(
        LauncherItem(
            "screen:player", "Media player", "A big curved screen with playback controls", LauncherTab.SCREENS,
            OpenAppCommand("media:cinema", WindowKind.MEDIA_PLAYER), "media:cinema",
        ),
    )
    add(
        LauncherItem(
            "screen:cable", "USB-C input", "Steam Deck, Switch 2, PS5 or a laptop", LauncherTab.SCREENS,
            OpenAppCommand("dp_in", WindowKind.DP_IN_STREAM), "dp_in",
        ),
    )
}

/** Searching looks everywhere; otherwise only the chosen tab shows. Title matches come first. */
fun filterLauncher(items: List<LauncherItem>, tab: LauncherTab, query: String): List<LauncherItem> {
    val needle = query.trim()
    if (needle.isEmpty()) return items.filter { it.tab == tab }
    return items
        .filter { it.title.contains(needle, true) || it.detail.contains(needle, true) || it.target.contains(needle, true) }
        .sortedBy {
            when {
                it.title.startsWith(needle, true) -> 0
                it.title.contains(needle, true) -> 1
                else -> 2
            }
        }
}

@Composable
fun AppLauncher(
    installedApps: List<InstalledAppInfo>,
    onDismiss: () -> Unit,
    onCommand: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableStateOf(LauncherTab.APPS) }
    var query by rememberSaveable { mutableStateOf("") }
    val worlds = LocalWorldViews.current != null
    val items = remember(installedApps, worlds) { launcherItems(installedApps).filter { worlds || it.tab != LauncherTab.WORLDS } }
    val shown = remember(items, tab, query) { filterLauncher(items, tab, query) }
    val gridState = rememberLazyGridState()
    // A scrolled list keeps its old anchor when results shrink, which can hide
    // the top search matches until the user scrolls back up.
    LaunchedEffect(tab, query, worlds) { gridState.scrollToItem(0) }
    val open: (AuraCommand) -> Unit = {
        onCommand(it)
        onDismiss()
    }

    Column(modifier.fillMaxSize().testTag("launcher").padding(start = 28.dp, end = 28.dp, top = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("Open something", style = MaterialTheme.typography.headlineSmall, maxLines = 1, modifier = Modifier.semantics { heading() })
            AuraTextField(
                query, { query = it }, if (worlds) "Search apps, sites and worlds" else "Search apps and sites",
                modifier = Modifier.weight(1f),
                icon = AuraIcons.Search,
                trailing = if (query.isEmpty()) null else ({ AuraIconButton(AuraIcons.Close, "Clear search", { query = "" }) }),
            )
            AuraIconButton(AuraIcons.Close, "Close", onDismiss)
        }
        if (query.isBlank()) {
            AuraSegmented(LauncherTab.entries.filter { worlds || it != LauncherTab.WORLDS }, tab, { it.label }, { tab = it }, Modifier.fillMaxWidth().padding(top = 16.dp))
        }
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (query.isBlank()) "No apps available" else "Nothing matches “${query.trim()}”",
                    style = MaterialTheme.typography.bodyLarge,
                    color = AuraPalette.TextSecondary,
                )
            }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(132.dp),
            state = gridState,
            modifier = Modifier.fillMaxSize().padding(top = 16.dp).testTag("launcher-grid"),
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                shown,
                key = { it.id },
                span = { GridItemSpan(if (it.tab == LauncherTab.APPS || it.tab == LauncherTab.WEB) 1 else minOf(2, maxLineSpan)) },
            ) { item ->
                when (item.tab) {
                    LauncherTab.APPS, LauncherTab.WEB -> AppTile(item) { open(item.command) }
                    LauncherTab.WORLDS -> WorldCard(
                        item,
                        onOpen = { open(item.command) },
                        onEnter = { open(LaunchBloodXrWorldCommand(item.target, immersive = true)) },
                    )
                    LauncherTab.SCREENS -> ScreenCard(item) { open(item.command) }
                }
            }
        }
    }
}

@Composable
private fun AppTile(item: LauncherItem, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 128.dp).auraClickable(AuraTileShape, onClick = onClick).padding(horizontal = 6.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(item.target, item.title, 64.dp)
        Text(item.title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun WorldCard(item: LauncherItem, onOpen: () -> Unit, onEnter: () -> Unit) {
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().auraClickable(AuraTileShape, onClick = onOpen).background(AuraPalette.Raised)
                .border(1.5.dp, AuraPalette.Line, AuraTileShape),
        ) {
            WorldArt(item.target, Modifier.fillMaxWidth().aspectRatio(2.1f))
            Column(Modifier.padding(start = 16.dp, end = 64.dp, top = 12.dp, bottom = 14.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.detail, style = MaterialTheme.typography.bodySmall, color = AuraPalette.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AuraIconButton(
            AuraIcons.Expand, "Step inside ${item.title}", onEnter,
            Modifier.align(Alignment.BottomEnd).padding(10.dp), tint = AuraPalette.TextPrimary, fill = AuraPalette.High,
        )
    }
}

@Composable
private fun ScreenCard(item: LauncherItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 96.dp).auraClickable(AuraTileShape, onClick = onClick).background(AuraPalette.Raised)
            .border(1.5.dp, AuraPalette.Line, AuraTileShape).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AuraIconTile(if (item.target == "dp_in") AuraIcons.Cable else AuraIcons.Cinema, Aura.colors.primary, 56.dp)
        Column {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            Text(item.detail, style = MaterialTheme.typography.bodySmall, color = AuraPalette.TextSecondary)
        }
    }
}
