package com.bloodaura.workspace.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.sp
import com.bloodaura.workspace.ui.theme.AuraPalette

/**
 * Additive-optics spatial browser chrome:
 *  - top bar with back / forward + URL omnibox + GO
 *  - Optical Reader toggle (pure-black #000000 transparent reading mode)
 *  - multi-tab strip with tear-out button (⧉) to float any tab as its own 3D window
 *  - Blood XR launch badge when the active tab is on a WebXR / Blood XR page
 *
 * Everything renders on pure black (#000000) with luminous hairline rims and
 * zero opaque card fills so XREAL Aura's additive optics stay see-through.
 */
@Composable
fun SpatialBrowserChrome(
    manager: SpatialBrowserManager,
    onLaunchFullSpace: (WebXrSiteInfo) -> Unit = { _ -> },
    modifier: Modifier = Modifier,
    accent: Color = AuraPalette.Crimson,
    accentSecondary: Color = AuraPalette.PrismCyan,
    content: @Composable (SpatialTab?) -> Unit = { _ -> },
) {
    val state by manager.state.collectAsState()
    SpatialBrowserChrome(
        state = state,
        onNavigate = { input ->
            if (manager.activeTab == null) {
                manager.openTab(url = input)
            } else {
                manager.navigateActive(input)
            }
        },
        onSelectTab = { id -> manager.selectTab(id) },
        onCloseTab = { id -> manager.closeTab(id) },
        onNewTab = { manager.openTab() },
        onTearOutTab = { id -> manager.tearOutTab(id) },
        onToggleReader = { id -> manager.toggleReaderMode(id) },
        onBack = { manager.navigateBack() },
        onForward = { manager.navigateForward() },
        onLaunchFullSpace = onLaunchFullSpace,
        modifier = modifier,
        accent = accent,
        accentSecondary = accentSecondary,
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
    onLaunchFullSpace: (WebXrSiteInfo) -> Unit = { _ -> },
    modifier: Modifier = Modifier,
    accent: Color = AuraPalette.Crimson,
    accentSecondary: Color = AuraPalette.PrismCyan,
    content: @Composable (SpatialTab?) -> Unit = { _ -> },
) {
    val activeTab = state.activeTab
    val webXrSite = activeTab?.webXrSite
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AuraPalette.PureBlack),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            SpatialBrowserTopBar(
                state = state,
                onNavigate = onNavigate,
                onToggleReader = onToggleReader,
                onBack = onBack,
                onForward = onForward,
                accent = accent,
                accentSecondary = accentSecondary,
            )
            Spacer(Modifier.height(6.dp))
            SpatialBrowserTabStrip(
                state = state,
                onSelectTab = onSelectTab,
                onCloseTab = onCloseTab,
                onTearOutTab = onTearOutTab,
                onNewTab = onNewTab,
                accent = accent,
            )
            if (webXrSite != null) {
                Spacer(Modifier.height(6.dp))
                BloodXrLaunchBadge(
                    site = webXrSite,
                    accent = accent,
                    onClick = { onLaunchFullSpace(webXrSite) },
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            content(activeTab)
        }
    }
}

@Composable
fun SpatialBrowserTopBar(
    state: SpatialBrowserState,
    onNavigate: (String) -> Unit,
    onToggleReader: (String) -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = AuraPalette.Crimson,
    accentSecondary: Color = AuraPalette.PrismCyan,
) {
    val active = state.activeTab
    var omnibox by remember(active?.id) { mutableStateOf(active?.displayUrl ?: "") }
    LaunchedEffect(active?.id, active?.url) {
        omnibox = active?.displayUrl ?: ""
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        NavGlyphButton(
            glyph = "‹",
            enabled = active?.canGoBack == true,
            accent = accentSecondary,
            onClick = onBack,
        )
        NavGlyphButton(
            glyph = "›",
            enabled = active?.canGoForward == true,
            accent = accentSecondary,
            onClick = onForward,
        )
        BasicTextField(
            value = omnibox,
            onValueChange = { omnibox = it },
            modifier = Modifier
                .weight(1f)
                .height(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AuraPalette.GlassTint.copy(alpha = 0.35f))
                .border(1.dp, accentSecondary.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            textStyle = TextStyle(
                color = AuraPalette.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            singleLine = true,
            cursorBrush = SolidColor(accentSecondary),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (omnibox.isEmpty()) {
                        Text(
                            text = "Search or enter URL",
                            style = MaterialTheme.typography.labelSmall,
                            color = AuraPalette.TextMuted,
                            maxLines = 1,
                        )
                    }
                    innerTextField()
                }
            },
        )
        BrowserChromeButton(
            label = "GO",
            active = true,
            accent = accent,
            onClick = { onNavigate(omnibox) },
        )
        if (active != null) {
            BrowserChromeButton(
                label = "◐ OPTICAL READER",
                active = active.readerModeEnabled,
                accent = accentSecondary,
                onClick = { onToggleReader(active.id) },
            )
        }
    }
}

@Composable
fun SpatialBrowserTabStrip(
    state: SpatialBrowserState,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onTearOutTab: (String) -> Unit,
    onNewTab: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = AuraPalette.Crimson,
) {
    val docked = state.dockedTabs
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (docked.isEmpty()) {
                Text(
                    text = if (state.floatingTabs.isEmpty()) {
                        "NO TABS — TAP ＋"
                    } else {
                        "${state.floatingTabs.size} FLOATING · TAP ＋"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AuraPalette.TextMuted,
                    maxLines = 1,
                )
            }
            docked.forEach { tab ->
                SpatialTabChip(
                    tab = tab,
                    selected = tab.id == state.activeTabId,
                    accent = accent,
                    onSelect = { onSelectTab(tab.id) },
                    onClose = { onCloseTab(tab.id) },
                    onTearOut = { onTearOutTab(tab.id) },
                )
            }
        }
        BrowserChromeButton(
            label = "＋ TAB",
            active = false,
            accent = accent,
            onClick = onNewTab,
        )
    }
}

@Composable
fun SpatialTabChip(
    tab: SpatialTab,
    selected: Boolean,
    accent: Color,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onTearOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(
                if (selected) accent.copy(alpha = 0.16f) else AuraPalette.GlassTint.copy(alpha = 0.22f),
            )
            .border(
                width = 1.dp,
                color = if (selected) accent.copy(alpha = 0.9f) else AuraPalette.Hairline.copy(alpha = 0.6f),
                shape = shape,
            )
            .clickable(onClick = onSelect)
            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (tab.webXrSite != null) "◈" else tab.faviconGlyph,
            color = if (tab.webXrSite != null) accent else if (selected) AuraPalette.TextPrimary else AuraPalette.TextMuted,
            style = MaterialTheme.typography.labelSmall,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = tab.title,
            color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 128.dp),
        )
        Spacer(Modifier.width(4.dp))
        TabGlyphButton(glyph = "⧉", tint = accent, onClick = onTearOut)
        Spacer(Modifier.width(2.dp))
        TabGlyphButton(glyph = "✕", tint = AuraPalette.TextSecondary, onClick = onClose)
    }
}

/** One-tap "Blood XR · Enter Full Space" launch badge for WebXR pages. */
@Composable
fun BloodXrLaunchBadge(
    site: WebXrSiteInfo,
    accent: Color = AuraPalette.Crimson,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(accent.copy(alpha = 0.16f))
            .border(1.5.dp, accent, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "◈",
            color = accent,
            style = MaterialTheme.typography.labelMedium,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = site.badgeText,
            color = AuraPalette.TextPrimary,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        if (!site.isBloodXrHost) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = site.label.uppercase(),
                color = accent,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun BrowserChromeButton(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(10.dp)
    val outline = if (active) accent.copy(alpha = 0.9f) else AuraPalette.Hairline.copy(alpha = 0.7f)
    val textColor = when {
        !enabled -> AuraPalette.TextMuted.copy(alpha = 0.45f)
        active -> AuraPalette.TextPrimary
        else -> AuraPalette.TextSecondary
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (active) accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (enabled) outline else outline.copy(alpha = 0.35f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun NavGlyphButton(
    glyph: String,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
    val tint = if (enabled) accent else AuraPalette.TextMuted.copy(alpha = 0.45f)
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(shape)
            .background(if (enabled) accent.copy(alpha = 0.10f) else Color.Transparent)
            .border(1.dp, tint.copy(alpha = if (enabled) 0.7f else 0.3f), shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            color = tint,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun TabGlyphButton(
    glyph: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            color = tint,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}
