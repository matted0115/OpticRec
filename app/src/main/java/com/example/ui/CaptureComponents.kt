package com.example.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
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
import com.example.ui.theme.OnOpticalWhite
import com.example.ui.theme.OpticalWhite
import com.example.ui.theme.OutlineHairline
import com.example.ui.theme.OutlineSubtle
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.theme.SurfaceCard
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfacePitch

@Composable
internal fun CaptureModeSwitcher(
    selected: CaptureMode,
    enabled: Boolean,
    onSelect: (CaptureMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val items = listOf(
        Triple(CaptureMode.SCREEN_VIDEO, Icons.Rounded.Videocam, stringResource(R.string.mode_screen)),
        Triple(CaptureMode.AUDIO_ONLY, Icons.Rounded.GraphicEq, stringResource(R.string.mode_audio_only))
    )

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, OutlineHairline),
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
                    targetValue = if (isSelected) OpticalWhite else Color.Transparent,
                    label = "mode_bg"
                )
                val fgColor by animateColorAsState(
                    targetValue = if (isSelected) OnOpticalWhite else MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
internal fun LiveAudioLevelMeter(
    level: Float,
    isPaused: Boolean
) {
    val smoothLevel by animateFloatAsState(
        targetValue = if (isPaused) 0f else level.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 90),
        label = "audio_level"
    )
    Canvas(
        modifier = Modifier
            .width(168.dp)
            .height(10.dp)
    ) {
        val barCount = 18
        val gap = 3.dp.toPx()
        val barWidth = (size.width - gap * (barCount - 1)) / barCount
        val activeBars = (smoothLevel * barCount).toInt()
        for (i in 0 until barCount) {
            val isLit = i < activeBars
            val barColor = when {
                !isLit -> OutlineHairline
                i >= 15 -> RecordCrimson
                i >= 11 -> StudioAmber
                else -> StudioEmerald
            }
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x = i * (barWidth + gap), y = 2.dp.toPx()),
                size = Size(width = barWidth, height = size.height - 4.dp.toPx()),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )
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
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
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
    val haptic = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfacePitch,
        border = BorderStroke(1.dp, OutlineSubtle),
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
                    targetValue = if (isSelected) OpticalWhite else Color.Transparent,
                    label = "seg_bg"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) OnOpticalWhite else MaterialTheme.colorScheme.onSurfaceVariant,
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
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items.forEach { (option, icon, supported) ->
            val isSelected = option == selected
            val canClick = enabled && supported
            val containerColor by animateColorAsState(
                targetValue = if (isSelected) SurfaceElevated else SurfacePitch,
                label = "audio_bg"
            )
            val borderColor by animateColorAsState(
                targetValue = if (isSelected) OpticalWhite else OutlineSubtle,
                label = "audio_border"
            )
            val contentColor by animateColorAsState(
                targetValue = if (isSelected) OpticalWhite else MaterialTheme.colorScheme.onSurfaceVariant,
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
                shape = RoundedCornerShape(16.dp),
                color = containerColor,
                border = BorderStroke(if (isSelected) 1.25.dp else 1.dp, borderColor),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 64.dp)
                    .testTag("audio_option_${option.name.lowercase()}")
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = option.label,
                        tint = contentColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = option.shortLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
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
