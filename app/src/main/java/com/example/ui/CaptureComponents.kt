package com.example.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AudioSourceOption
import com.example.model.CaptureMode
import com.example.model.StudioPreset
import com.example.ui.theme.OpticRecThemeTokens

@Composable
internal fun StudioPresetStrip(
    enabled: Boolean,
    activePreset: StudioPreset?,
    onSelectPreset: (StudioPreset) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    val haptic = LocalHapticFeedback.current
    val presets = listOf(
        StudioPreset.PRO_120 to Icons.Rounded.Speed,
        StudioPreset.CINEMA_MASTER to Icons.Rounded.Movie,
        StudioPreset.CREATOR_MIX to Icons.Rounded.RecordVoiceOver,
        StudioPreset.LOSSLESS_AUDIO to Icons.Rounded.AutoAwesome
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        presets.forEach { (preset, icon) ->
            val isActive = preset == activePreset
            val bg by animateColorAsState(
                targetValue = if (isActive) palette.opticalCyanContainer else palette.surfaceCard,
                label = "preset_bg"
            )
            val border by animateColorAsState(
                targetValue = if (isActive) palette.opticalCyan.copy(alpha = 0.7f) else palette.outlineHairline,
                label = "preset_border"
            )
            val accent by animateColorAsState(
                targetValue = if (isActive) palette.opticalCyan else MaterialTheme.colorScheme.onSurface,
                label = "preset_fg"
            )

            Surface(
                onClick = {
                    if (enabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectPreset(preset)
                    }
                },
                enabled = enabled,
                shape = RoundedCornerShape(16.dp),
                color = bg,
                border = BorderStroke(if (isActive) 1.2.dp else 1.dp, border),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("studio_preset_${preset.id}")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Column {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = accent,
                            maxLines = 1
                        )
                        Text(
                            text = preset.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CaptureModeSwitcher(
    selected: CaptureMode,
    enabled: Boolean,
    onSelect: (CaptureMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    val haptic = LocalHapticFeedback.current
    val items = listOf(
        Triple(CaptureMode.SCREEN_VIDEO, Icons.Rounded.Videocam, stringResource(R.string.mode_screen)),
        Triple(CaptureMode.AUDIO_ONLY, Icons.Rounded.GraphicEq, stringResource(R.string.mode_audio_only))
    )

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = palette.surfaceCard,
        border = BorderStroke(1.dp, palette.outlineHairline),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items.forEach { (mode, icon, label) ->
                val isSelected = mode == selected
                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) palette.opticalWhite else Color.Transparent,
                    label = "mode_bg"
                )
                val fgColor by animateColorAsState(
                    targetValue = if (isSelected) palette.onOpticalWhite else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "mode_fg"
                )

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(bgColor)
                        .clickable(
                            enabled = enabled,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(mode)
                                }
                            }
                        )
                        .testTag("capture_mode_${mode.name.lowercase()}"),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = fgColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Dual-channel Stereo Left / Right ballistic VU meter for live audio monitoring.
 */
@Composable
internal fun StereoBallisticVuMeter(
    levelLeft: Float,
    levelRight: Float,
    isPaused: Boolean
) {
    val palette = OpticRecThemeTokens.palette
    val smoothL by animateFloatAsState(
        targetValue = if (isPaused) 0f else levelLeft.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 80),
        label = "vu_left"
    )
    val smoothR by animateFloatAsState(
        targetValue = if (isPaused) 0f else levelRight.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 80),
        label = "vu_right"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        SingleChannelVuRow(label = "L", level = smoothL, palette = palette)
        SingleChannelVuRow(label = "R", level = smoothR, palette = palette)
    }
}

@Composable
private fun SingleChannelVuRow(
    label: String,
    level: Float,
    palette: com.example.ui.theme.StudioPalette
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(14.dp)
        )
        Canvas(
            modifier = Modifier
                .width(176.dp)
                .height(7.dp)
        ) {
            val barCount = 22
            val gap = 2.5.dp.toPx()
            val barW = (size.width - gap * (barCount - 1)) / barCount
            val active = (level * barCount).toInt()
            for (i in 0 until barCount) {
                val lit = i < active
                val color = when {
                    !lit -> palette.outlineHairline
                    i >= 18 -> palette.recordCrimson
                    i >= 14 -> palette.studioAmber
                    else -> palette.studioEmerald
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x = i * (barW + gap), y = 0.5.dp.toPx()),
                    size = Size(width = barW, height = size.height - 1.dp.toPx()),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                )
            }
        }
    }
}

@Composable
internal fun ControlSectionHeader(
    icon: ImageVector,
    title: String,
    badge: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = badge,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun <T> SegmentedPillRow(
    options: List<T>,
    selected: T,
    enabled: Boolean,
    labelProvider: (T) -> String,
    tagPrefix: String,
    onSelect: (T) -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val haptic = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.surfacePitch,
        border = BorderStroke(1.dp, palette.outlineSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            options.forEachIndexed { index, item ->
                val isSelected = item == selected
                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) palette.opticalWhite else Color.Transparent,
                    label = "seg_bg"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) palette.onOpticalWhite else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "seg_fg"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(bgColor)
                        .clickable(
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = {
                                if (!isSelected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(item)
                                }
                            }
                        )
                        .testTag("${tagPrefix}_$index"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = labelProvider(item),
                        style = (if (options.size >= 4) {
                            MaterialTheme.typography.labelMedium
                        } else {
                            MaterialTheme.typography.labelLarge
                        }).copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun AudioSourceGrid(
    selected: AudioSourceOption,
    enabled: Boolean,
    supportsInternalAudio: Boolean,
    includeMute: Boolean = true,
    onSelect: (AudioSourceOption) -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val haptic = LocalHapticFeedback.current
    val items = buildList {
        add(Triple(AudioSourceOption.INTERNAL, Icons.Rounded.GraphicEq, supportsInternalAudio))
        add(Triple(AudioSourceOption.INTERNAL_AND_MIC, Icons.Rounded.RecordVoiceOver, supportsInternalAudio))
        add(Triple(AudioSourceOption.MIC, Icons.Rounded.Mic, true))
        if (includeMute) {
            add(Triple(AudioSourceOption.MUTE, Icons.Rounded.VolumeOff, true))
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items.forEach { (option, icon, supported) ->
            val isSelected = option == selected
            val canClick = enabled && supported
            val containerColor by animateColorAsState(
                targetValue = if (isSelected) palette.surfaceElevated else palette.surfacePitch,
                label = "audio_bg"
            )
            val borderColor by animateColorAsState(
                targetValue = if (isSelected) palette.opticalWhite else palette.outlineSubtle,
                label = "audio_border"
            )
            val contentColor by animateColorAsState(
                targetValue = if (isSelected) palette.opticalWhite else MaterialTheme.colorScheme.onSurfaceVariant,
                label = "audio_fg"
            )

            Surface(
                onClick = {
                    if (canClick && !isSelected) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(option)
                    }
                },
                enabled = canClick,
                shape = RoundedCornerShape(15.dp),
                color = containerColor,
                border = BorderStroke(if (isSelected) 1.25.dp else 1.dp, borderColor),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 58.dp)
                    .testTag("audio_option_${option.name.lowercase()}")
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = option.label,
                        tint = contentColor,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = option.shortLabel,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
