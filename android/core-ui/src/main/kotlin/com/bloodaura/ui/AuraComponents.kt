package com.bloodaura.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val AuraPanelShape = RoundedCornerShape(24.dp)
val AuraTileShape = RoundedCornerShape(16.dp)
val AuraControlShape = RoundedCornerShape(14.dp)

/**
 * Hover, press and focus feedback shared by every control. Hover matters most:
 * it is how someone knows their hand ray or gaze is on a target before pinching.
 */
private fun Modifier.auraFeedback(source: MutableInteractionSource, shape: Shape): Modifier = composed {
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val veil = when {
        pressed -> 0.20f
        hovered || focused -> 0.10f
        else -> 0f
    }
    this
        .border(2.dp, if (focused) AuraPalette.TextPrimary else Color.Transparent, shape)
        .clip(shape)
        .drawWithContent {
            drawContent()
            if (veil > 0f) drawRect(Color.White, alpha = veil)
        }
}

fun Modifier.auraClickable(
    shape: Shape = AuraControlShape,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    label: String? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    auraFeedback(source, shape)
        .clickable(source, indication = null, enabled = enabled, onClickLabel = label, role = role, onClick = onClick)
}

fun Modifier.auraSelectable(
    selected: Boolean,
    shape: Shape = AuraControlShape,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    auraFeedback(source, shape)
        .selectable(selected, source, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/** Opaque floating panel: bars, sheets and windows. */
@Composable
fun AuraPanel(
    modifier: Modifier = Modifier,
    shape: Shape = AuraPanelShape,
    rim: Color = Aura.colors.rim,
    rimWidth: Dp = 1.5.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(Aura.colors.surface)
            .border(rimWidth, rim, shape),
        content = content,
    )
}

enum class AuraButtonStyle { PRIMARY, SECONDARY, QUIET }

@Composable
fun AuraButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    style: AuraButtonStyle = AuraButtonStyle.SECONDARY,
    enabled: Boolean = true,
) {
    val fill = when {
        !enabled -> AuraPalette.Raised
        style == AuraButtonStyle.PRIMARY -> Aura.colors.primary
        style == AuraButtonStyle.SECONDARY -> AuraPalette.High
        else -> Color.Transparent
    }
    val ink = when {
        !enabled -> AuraPalette.TextMuted
        style == AuraButtonStyle.PRIMARY -> Color.Black
        else -> AuraPalette.TextPrimary
    }
    Row(
        modifier = modifier
            .heightIn(min = Aura.MinTarget)
            .auraClickable(enabled = enabled, onClick = onClick)
            .background(fill)
            .padding(horizontal = if (style == AuraButtonStyle.QUIET) 12.dp else 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        Text(text, color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun AuraIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = AuraPalette.TextSecondary,
    fill: Color = Color.Transparent,
    enabled: Boolean = true,
    size: Dp = Aura.MinTarget,
) {
    Box(
        modifier = modifier
            .size(size)
            .auraClickable(CircleShape, enabled = enabled, onClick = onClick)
            .background(fill)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) tint else AuraPalette.Line, modifier = Modifier.size(22.dp))
    }
}

/** On/off control that says what it is and whether it is on without relying on color. */
@Composable
fun AuraToggle(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .heightIn(min = Aura.MinTarget)
            .auraFeedback(source, AuraControlShape)
            .toggleable(checked, source, indication = null, role = Role.Switch, onValueChange = onCheckedChange)
            .background(if (checked) AuraPalette.High else Color.Transparent)
            .border(1.5.dp, if (checked) Aura.colors.primary else AuraPalette.Line, AuraControlShape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val lead = if (checked) AuraIcons.Check else icon
        if (lead != null) {
            Icon(lead, contentDescription = null, tint = if (checked) Aura.colors.primary else AuraPalette.TextMuted, modifier = Modifier.size(20.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (checked) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
            maxLines = 1,
        )
    }
}

/** Full-width settings row with a switch. */
@Composable
fun AuraSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .auraFeedback(source, AuraTileShape)
            .toggleable(checked, source, indication = null, role = Role.Switch, onValueChange = onCheckedChange)
            .background(AuraPalette.Raised)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = AuraPalette.TextMuted)
        }
        Box(
            Modifier
                .size(width = 52.dp, height = 30.dp)
                .clip(CircleShape)
                .background(if (checked) Aura.colors.primary else AuraPalette.Line)
                .padding(4.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(if (checked) Color.Black else AuraPalette.TextPrimary))
        }
    }
}

/** One choice out of a few, always all visible. */
@Composable
fun <T> AuraSegmented(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    description: (T) -> String = label,
) {
    Row(
        modifier = modifier
            .clip(AuraTileShape)
            .background(AuraPalette.Raised)
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = Aura.MinTarget)
                    .auraSelectable(isSelected, RoundedCornerShape(12.dp)) { onSelect(option) }
                    .background(if (isSelected) Aura.colors.primary else Color.Transparent)
                    .padding(horizontal = 6.dp)
                    .semantics { contentDescription = description(option) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(option),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) Color.Black else AuraPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Slider that follows the finger immediately and reports once, on release, so
 * dragging never floods the command bus.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuraSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    showLabel: Boolean = true,
    labelWidth: Dp = 0.dp,
) {
    var draft by remember { mutableFloatStateOf(value) }
    LaunchedEffect(value) { draft = value }
    val primary = Aura.colors.primary
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, contentDescription = null, tint = AuraPalette.TextSecondary, modifier = Modifier.size(22.dp))
        // Labels share a minimum width so stacked sliders start at the same place.
        if (showLabel) Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.widthIn(min = labelWidth))
        Slider(
            value = draft.coerceIn(range.start, range.endInclusive),
            onValueChange = { draft = it },
            onValueChangeFinished = { onCommit(draft) },
            valueRange = range,
            modifier = Modifier
                .weight(1f)
                .height(Aura.MinTarget)
                .semantics {
                    contentDescription = label
                    stateDescription = format(draft)
                },
            // The slider's touch area is only as tall as its thumb, so the thumb's box is a full target.
            thumb = {
                Box(Modifier.size(width = 24.dp, height = Aura.MinTarget), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(AuraPalette.TextPrimary))
                }
            },
            track = { state ->
                val span = state.valueRange.endInclusive - state.valueRange.start
                val fraction = if (span <= 0f) 0f else (state.value - state.valueRange.start) / span
                Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(AuraPalette.Line)) {
                    Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(8.dp).background(primary))
                }
            },
        )
        Text(
            format(draft),
            style = MaterialTheme.typography.labelMedium,
            color = AuraPalette.TextSecondary,
            modifier = Modifier.widthIn(min = 44.dp),
            maxLines = 1,
        )
    }
}

@Composable
fun AuraTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(AuraControlShape)
            .background(AuraPalette.Raised)
            .border(if (focused) 2.dp else 1.5.dp, if (focused) Aura.colors.primary else AuraPalette.Line, AuraControlShape)
            .padding(start = 16.dp, end = if (trailing == null) 16.dp else 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = AuraPalette.TextMuted, modifier = Modifier.size(20.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = AuraPalette.TextPrimary),
            cursorBrush = SolidColor(Aura.colors.primary),
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label },
            decorationBox = { inner ->
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(label, style = MaterialTheme.typography.bodyMedium, color = AuraPalette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    inner()
                }
            },
        )
        trailing?.invoke()
    }
}

/** A titled group of settings. */
@Composable
fun AuraSection(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = AuraPalette.TextMuted)
        }
        content()
    }
}

/** Icon in a tinted square; stands in for apps without a launcher icon. */
@Composable
fun AuraIconTile(icon: ImageVector, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.26f))
            .background(tint.copy(alpha = 0.20f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.52f))
    }
}

/** One option out of many, for lists that wrap or scroll. */
@Composable
fun AuraSelectablePill(
    text: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .heightIn(min = Aura.MinTarget)
            .auraSelectable(selected, onClick = onClick)
            .background(if (selected) AuraPalette.High else Color.Transparent)
            .border(1.5.dp, if (selected) accent else AuraPalette.Line, AuraControlShape)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
            maxLines = 1,
        )
    }
}
