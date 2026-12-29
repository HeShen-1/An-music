package com.anmusic.player.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anmusic.player.ui.theme.AnMusicColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val MAX_OVERLAY_TRACKS = 8

internal data class OverlayCapacityDecision<T>(
    val remainingSlots: Int,
    val candidates: List<T>,
    val accepted: List<T>,
    val truncatedCount: Int
) {
    val isFull: Boolean get() = remainingSlots <= 0
    val requiresWarning: Boolean get() = candidates.size > remainingSlots
}

internal fun <T> planOverlayBatch(
    items: List<T>,
    existingOverlayCount: Int,
    maxOverlays: Int = MAX_OVERLAY_TRACKS
): OverlayCapacityDecision<T> {
    val remaining = (maxOverlays - existingOverlayCount).coerceAtLeast(0)
    val accepted = items.take(remaining)
    return OverlayCapacityDecision(
        remainingSlots = remaining,
        candidates = items,
        accepted = accepted,
        truncatedCount = (items.size - accepted.size).coerceAtLeast(0)
    )
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

fun playbackStateLabel(isPlaying: Boolean, isBuffering: Boolean, playWhenReady: Boolean): String = when {
    isPlaying -> "播放中"
    isBuffering -> "缓冲中"
    playWhenReady -> "等待焦点"
    else -> "已暂停"
}

fun formatSpeed(speed: Float): String {
    val rounded = (speed * 100f).roundToInt() / 100f
    return if (abs(rounded - rounded.roundToInt()) < 0.001f) {
        String.format(Locale.US, "%.1f×", rounded)
    } else if (abs(rounded * 10f - (rounded * 10f).roundToInt()) < 0.01f) {
        String.format(Locale.US, "%.1f×", rounded)
    } else {
        String.format(Locale.US, "%.2f×", rounded)
    }
}

@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 1.dp,
        color = AnMusicColors.current.divider
    )
}

/**
 * Minimalist 48dp-minimum accessible icon button (WCAG & Android AX compliant).
 */
@Composable
fun MinimalIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = AnMusicColors.current.textSecondary,
    containerColor: Color = Color.Transparent,
    iconSize: Dp = 20.dp,
    visualSize: Dp = 32.dp,
    enabled: Boolean = true,
    stateDescriptionText: String? = null,
    toggled: Boolean? = null
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .then(
                if (toggled != null) Modifier.toggleable(toggled, enabled = enabled, role = Role.Switch) { onClick() }
                else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            )
            .semantics {
                this.contentDescription = contentDescription
                if (stateDescriptionText != null) {
                    this.stateDescription = stateDescriptionText
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(visualSize)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) tint else tint.copy(alpha = 0.35f),
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

/**
 * Sleek native-feeling minimalist chip/button:
 * - Outer hit box reserves a real 48dp accessible touch height (transparent)
 * - Inner visual surface stays refined and compact (30dp tall, crisp hairline border or solid fill)
 */
@Composable
fun MinimalActionChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    destructiveSelected: Boolean = false,
    accessibilityLabel: String = label,
    accessibilityState: String? = null,
    selectableOption: Boolean = false,
    compact: Boolean = false,
    selectionRole: Role? = null,
    toggled: Boolean? = null
) {
    val colors = AnMusicColors.current
    val bg = when {
        destructiveSelected -> colors.boostWarningSubtle
        selected -> colors.accent
        else -> colors.background
    }
    val fg = when {
        destructiveSelected -> colors.boostWarning
        selected -> colors.onAccent
        else -> colors.textPrimary
    }
    val border = if (!selected && !destructiveSelected) {
        BorderStroke(1.dp, colors.divider)
    } else {
        null
    }
    val shape = RoundedCornerShape(8.dp)

    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .then(
                when {
                    toggled != null -> Modifier.toggleable(toggled, role = Role.Checkbox) { onClick() }
                    selectionRole != null || selectableOption ->
                        Modifier.selectable(selected, role = selectionRole ?: Role.RadioButton, onClick = onClick)
                    else -> Modifier.clickable(role = Role.Button, onClick = onClick)
                }
            )
            .semantics {
                contentDescription = accessibilityLabel
                if (accessibilityState != null) {
                    stateDescription = accessibilityState
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = if (compact) 28.dp else 32.dp)
                .clip(shape)
                .background(bg)
                .then(if (border != null) Modifier.border(border, shape) else Modifier)
                .padding(
                    horizontal = if (compact) 10.dp else 12.dp,
                    vertical = if (compact) 4.dp else 6.dp
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                modifier = Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected || destructiveSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
                maxLines = 1
            )
        }
    }
}

/**
 * Clean borderless text control (no background bubble) inside a 48dp accessible hit area.
 * Ideal for minimalist transport controls (-15s, +15s, 1.0x) and quiet text links.
 */
@Composable
fun MinimalTextControl(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    textColor: Color = AnMusicColors.current.textPrimary,
    accessibilityLabel: String = label,
    accessibilityState: String? = null,
    compactSlot: Boolean = false
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClickLabel = accessibilityLabel, onClick = onClick)
            .semantics {
                contentDescription = accessibilityLabel
                if (accessibilityState != null) {
                    stateDescription = accessibilityState
                }
            }
            .padding(horizontal = if (compactSlot) 0.dp else 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            modifier = Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            maxLines = 1
        )
    }
}

/**
 * Sleek minimalist 2.5dp visual slider inside a generous 48dp touch target,
 * with optional haptic unity-gain snap (e.g., at 100% on a 0..200% volume slider)
 * and full TalkBack setProgress / progressBarRangeInfo + keyboard support.
 */
private val SliderInset = 7.dp

@Composable
fun AccessibleThinSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    contentDescription: String,
    valueTextDescription: (Float) -> String,
    modifier: Modifier = Modifier,
    activeTrackColor: Color = AnMusicColors.current.accent,
    inactiveTrackColor: Color = AnMusicColors.current.sliderTrack,
    thumbColor: Color = AnMusicColors.current.accent,
    unityTickValue: Float? = null,
    snapTolerance: Float = 4f,
    commitOnRelease: Boolean = false,
    onPreviewChange: (Float?) -> Unit = {},
    onDraggingChanged: ((Boolean) -> Unit)? = null,
    keyboardStep: Float? = null,
    enabled: Boolean = true
) {
    val haptic = LocalHapticFeedback.current
    val changeValue by rememberUpdatedState(onValueChange)
    val changePreview by rememberUpdatedState(onPreviewChange)
    val changeDragging by rememberUpdatedState(onDraggingChanged)
    var preview by remember(valueRange, enabled) { mutableStateOf<Float?>(null) }
    var focused by remember { mutableStateOf(false) }
    val displayValue = (preview ?: value).coerceIn(valueRange.start, valueRange.endInclusive)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = (displayValue - valueRange.start) / span
    val step = keyboardStep ?: span / 20f

    fun updateValue(target: Float): Boolean {
        val clamped = target.coerceIn(valueRange.start, valueRange.endInclusive)
        if (clamped == displayValue) return false
        changeValue(clamped)
        return true
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics {
                this.contentDescription = contentDescription
                this.stateDescription = valueTextDescription(displayValue)
                progressBarRangeInfo = ProgressBarRangeInfo(displayValue, valueRange)
                if (enabled) setProgress(action = ::updateValue) else disabled()
            }
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val delta = when (event.key) {
                    Key.DirectionLeft, Key.DirectionDown -> -step
                    Key.DirectionRight, Key.DirectionUp -> step
                    Key.PageDown -> -step * 4
                    Key.PageUp -> step * 4
                    else -> return@onKeyEvent false
                }
                updateValue(displayValue + delta)
                true
            }
            .focusable(enabled)
            .then(
                if (!enabled) Modifier else Modifier
                    .pointerInput(valueRange, unityTickValue, snapTolerance) {
                        detectTapGestures { offset ->
                            val mapped = sliderValueAt(offset.x, size.width.toFloat(), SliderInset.toPx(), valueRange)
                            val snapped = snapSliderValue(mapped, unityTickValue, snapTolerance)
                            if (mapped != snapped) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            changeValue(snapped)
                        }
                    }
                    .pointerInput(valueRange, unityTickValue, snapTolerance, commitOnRelease) {
                        var snappedLast = false
                        var isDragging = false
                        fun previewAt(x: Float) {
                            val mapped = sliderValueAt(x, size.width.toFloat(), SliderInset.toPx(), valueRange)
                            val snapped = snapSliderValue(mapped, unityTickValue, snapTolerance)
                            val snappedNow = unityTickValue != null && snapped == unityTickValue
                            if (snappedNow && !snappedLast) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            snappedLast = snappedNow
                            preview = snapped
                            changePreview(snapped)
                            if (!commitOnRelease) changeValue(snapped)
                        }
                        fun clearPreview() {
                            preview = null
                            snappedLast = false
                            changePreview(null)
                            if (isDragging) {
                                isDragging = false
                                changeDragging?.invoke(false)
                            }
                        }
                        try {
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    isDragging = true
                                    changeDragging?.invoke(true)
                                    previewAt(it.x)
                                },
                                onDragEnd = {
                                    if (commitOnRelease) preview?.let(changeValue)
                                    clearPreview()
                                },
                                onDragCancel = ::clearPreview,
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    previewAt(change.position.x)
                                }
                            )
                        } finally {
                            clearPreview()
                        }
                    }
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
        ) {
            val centerY = size.height / 2f
            val pad = SliderInset.toPx()
            val usableWidth = (size.width - pad * 2f).coerceAtLeast(1f)
            val strokeW = if (preview != null || focused) 3.5.dp.toPx() else 2.5.dp.toPx()

            // Inactive track
            drawLine(
                color = inactiveTrackColor,
                start = Offset(pad, centerY),
                end = Offset(pad + usableWidth, centerY),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )

            // Unity gain 100% tick mark
            if (unityTickValue != null) {
                val tickFrac = ((unityTickValue - valueRange.start) / span).coerceIn(0f, 1f)
                val tickX = pad + usableWidth * tickFrac
                drawLine(
                    color = inactiveTrackColor,
                    start = Offset(tickX, centerY - 5.dp.toPx()),
                    end = Offset(tickX, centerY + 5.dp.toPx()),
                    strokeWidth = 1.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Active track
            val thumbX = pad + usableWidth * fraction
            drawLine(
                color = activeTrackColor,
                start = Offset(pad, centerY),
                end = Offset(thumbX, centerY),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )

            // Crisp minimalist thumb
            val thumbRadius = if (preview != null || focused) 6.5.dp.toPx() else 4.8.dp.toPx()
            drawCircle(
                color = thumbColor,
                radius = thumbRadius,
                center = Offset(thumbX, centerY)
            )
        }
    }
}

internal fun sliderValueAt(x: Float, width: Float, inset: Float, range: ClosedFloatingPointRange<Float>): Float {
    val fraction = ((x - inset) / (width - inset * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
    return range.start + fraction * (range.endInclusive - range.start)
}

private fun snapSliderValue(value: Float, unity: Float?, tolerance: Float): Float =
    if (unity != null && abs(value - unity) <= tolerance) unity else value

@Composable
fun TimelineSlider(
    mediaUri: String,
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    label: String,
    color: Color = AnMusicColors.current.textSecondary,
    activeColor: Color = AnMusicColors.current.accent,
    inactiveColor: Color = AnMusicColors.current.sliderTrack,
    onDraggingChanged: ((Boolean) -> Unit)? = null
) {
    key(mediaUri, durationMs) {
        var preview by remember { mutableStateOf<Float?>(null) }
        val duration = durationMs.coerceAtLeast(1)
        fun describe(position: Float) = "已播放 ${formatDurationMs(position.toLong())}，总时长 ${formatDurationMs(durationMs)}"
        val elapsed = formatDurationMs(preview?.toLong() ?: positionMs)
        val total = formatDurationMs(durationMs)
        val slider: @Composable (Modifier) -> Unit = { sliderModifier ->
            AccessibleThinSlider(
                value = positionMs.coerceIn(0L, duration).toFloat(),
                valueRange = 0f..duration.toFloat(),
                onValueChange = { onSeek(it.toLong()) },
                contentDescription = label,
                valueTextDescription = ::describe,
                modifier = sliderModifier,
                activeTrackColor = activeColor,
                inactiveTrackColor = inactiveColor,
                thumbColor = activeColor,
                commitOnRelease = true,
                onPreviewChange = { preview = it },
                onDraggingChanged = onDraggingChanged,
                keyboardStep = 15_000f,
                enabled = durationMs > 0
            )
        }
        if (LocalDensity.current.fontScale >= 1.5f) {
            Column {
                Text("$elapsed / $total", color = color, style = MaterialTheme.typography.labelSmall)
                slider(Modifier.fillMaxWidth())
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(elapsed, color = color, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.width(8.dp))
                slider(Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(total, color = color, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
fun MinimalEmptyState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(14.dp))
            MinimalActionChip(
                label = actionLabel,
                selected = true,
                onClick = onAction
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeedSelectorDialog(
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = AnMusicColors.current
    val presets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
    var sliderVal by remember(currentSpeed) { mutableFloatStateOf(currentSpeed) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textPrimary,
        title = {
            Text(
                text = "播放倍速 · ${formatSpeed(sliderVal)}",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "变速不变调（0.25× – 3.0×）",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                AccessibleThinSlider(
                    value = sliderVal,
                    valueRange = 0.25f..3.0f,
                    unityTickValue = 1.0f,
                    snapTolerance = 0.06f,
                    onValueChange = { raw ->
                        val stepped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.25f, 3.0f)
                        sliderVal = stepped
                        onSelectSpeed(stepped)
                    },
                    contentDescription = "调节播放倍速",
                    valueTextDescription = ::formatSpeed,
                    keyboardStep = 0.05f
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    presets.forEach { sp ->
                        val active = abs(sliderVal - sp) < 0.02f
                        MinimalActionChip(
                            label = formatSpeed(sp),
                            selected = active,
                            compact = true,
                            onClick = {
                                sliderVal = sp
                                onSelectSpeed(sp)
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
