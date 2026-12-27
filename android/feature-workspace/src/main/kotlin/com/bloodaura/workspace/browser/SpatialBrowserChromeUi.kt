package com.bloodaura.workspace.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraButtonStyle
import com.bloodaura.ui.AuraControlShape
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraTextField
import com.bloodaura.ui.AuraToggle
import com.bloodaura.ui.auraSelectable
import com.bloodaura.workspace.ui.horizontalScrollable

/** Address bar and tabs around a web page, wired to a [SpatialBrowserManager]. */
@Composable
fun SpatialBrowserChrome(
    manager: SpatialBrowserManager,
    modifier: Modifier = Modifier,
    onLaunchFullSpace: (WebXrSiteInfo) -> Unit = {},
    content: @Composable (SpatialTab?) -> Unit = {},
) {
    val state by manager.state.collectAsState()
    SpatialBrowserChrome(
        state = state,
        onNavigate = { input -> if (manager.activeTab == null) manager.openTab(url = input) else manager.navigateActive(input) },
        onSelectTab = { manager.selectTab(it) },
        onCloseTab = { manager.closeTab(it) },
        onNewTab = { manager.openTab() },
        onTearOutTab = { manager.tearOutTab(it) },
        onToggleReader = { manager.toggleReaderMode(it) },
        onBack = { manager.navigateBack() },
        onForward = { manager.navigateForward() },
        modifier = modifier,
        onLaunchFullSpace = onLaunchFullSpace,
        content = content,
    )
}

@Composable
fun SpatialBrowserChrome(
    state: SpatialBrowserState,
    onNavigate: (String) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onTearOutTab: (String) -> Unit,
    onToggleReader: (String) -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    modifier: Modifier = Modifier,
    onLaunchFullSpace: (WebXrSiteInfo) -> Unit = {},
    content: @Composable (SpatialTab?) -> Unit = {},
) {
    val active = state.activeTab
    Column(modifier.fillMaxSize().background(AuraPalette.PureBlack)) {
        Column(
            Modifier.fillMaxWidth().background(AuraPalette.Surface).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AuraIconButton(AuraIcons.Back, "Back", onBack, enabled = active?.canGoBack == true)
                AuraIconButton(AuraIcons.Forward, "Forward", onForward, enabled = active?.canGoForward == true)
                // Starts over whenever the page changes, so it never shows a stale address.
                var address by remember(active?.id, active?.url) { mutableStateOf(active?.displayUrl.orEmpty()) }
                val go = { if (address.isNotBlank()) onNavigate(address.trim()) }
                AuraTextField(
                    address, { address = it }, "Search or type an address", Modifier.weight(1f).padding(horizontal = 6.dp), AuraIcons.Search,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { go() }),
                    trailing = { AuraIconButton(AuraIcons.Forward, "Go", go, enabled = address.isNotBlank()) },
                )
                if (active != null) AuraToggle("Reader", active.readerModeEnabled, { onToggleReader(active.id) }, icon = AuraIcons.Book)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.weight(1f, fill = false).horizontalScrollable(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.dockedTabs.forEach { tab ->
                        TabChip(tab, tab.id == state.activeTabId, { onSelectTab(tab.id) }, { onCloseTab(tab.id) }, { onTearOutTab(tab.id) })
                    }
                }
                AuraIconButton(AuraIcons.Plus, "New tab", onNewTab)
                if (state.floatingTabCount > 0) {
                    Text(
                        "${state.floatingTabCount} floating nearby",
                        style = MaterialTheme.typography.labelMedium, color = AuraPalette.TextMuted, maxLines = 1,
                    )
                }
            }
            active?.webXrSite?.let { site ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    AuraButton("Step inside", { onLaunchFullSpace(site) }, icon = AuraIcons.Expand, style = AuraButtonStyle.PRIMARY)
                    Text(
                        "${site.label} has a 3D version you can walk into.",
                        style = MaterialTheme.typography.bodyMedium, color = AuraPalette.TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) { content(active) }
    }
}

@Composable
private fun TabChip(tab: SpatialTab, selected: Boolean, onSelect: () -> Unit, onClose: () -> Unit, onFloat: () -> Unit) {
    Row(
        Modifier
            .clip(AuraControlShape)
            .background(if (selected) AuraPalette.High else AuraPalette.Raised)
            .border(1.5.dp, if (selected) Aura.colors.primary else Color.Transparent, AuraControlShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.heightIn(min = Aura.MinTarget).auraSelectable(selected, role = Role.Tab, onClick = onSelect).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                if (tab.webXrSite != null) AuraIcons.World else AuraIcons.Globe, contentDescription = null,
                tint = if (selected) Aura.colors.primary else AuraPalette.TextMuted, modifier = Modifier.size(18.dp),
            )
            Text(
                tab.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
                modifier = Modifier.widthIn(max = 160.dp),
            )
        }
        // Only the tab in front carries its extra actions, so a crowded strip stays readable.
        if (selected) AuraIconButton(AuraIcons.AppWindow, "Float ${tab.title} on its own", onFloat)
        AuraIconButton(AuraIcons.Close, "Close ${tab.title}", onClose)
    }
}
