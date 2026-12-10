package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AudioQualityOption
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.CountdownOption
import com.example.model.FramePacingMode
import com.example.model.HardwareProfile
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.ResolvedEncoderConfig
import com.example.ui.theme.OpticRecThemeTokens
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioSettingsSheet(
    settings: RecordingSettings,
    hardwareProfile: HardwareProfile,
    resolvedConfig: ResolvedEncoderConfig,
    isLocked: Boolean,
    onSelectCodec: (CodecPreference) -> Unit,
    onSelectQuality: (BitrateQuality) -> Unit,
    onSelectFramePacing: (FramePacingMode) -> Unit,
    onToggleGpuSharpness: (Boolean) -> Unit,
    onSelectAudioQuality: (AudioQualityOption) -> Unit,
    onChangeInternalGain: (Float) -> Unit,
    onChangeMicGain: (Float) -> Unit,
    onSelectOrientation: (OrientationOption) -> Unit,
    onSelectCountdown: (CountdownOption) -> Unit,
    onToggleAutoMinimize: (Boolean) -> Unit,
    onOpenBatterySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isAudioOnly = settings.captureMode == CaptureMode.AUDIO_ONLY

    val codecOptions = remember(hardwareProfile.supportsAv1Hw) {
        if (hardwareProfile.supportsAv1Hw) {
            listOf(CodecPreference.AUTO, CodecPreference.AVC_H264, CodecPreference.HEVC_H265, CodecPreference.AV1)
        } else {
            listOf(CodecPreference.AUTO, CodecPreference.AVC_H264, CodecPreference.HEVC_H265)
        }
    }
    val audioQualityOptions = remember(isAudioOnly) {
        if (isAudioOnly) AudioQualityOption.entries
        else listOf(AudioQualityOption.AAC_192, AudioQualityOption.AAC_256, AudioQualityOption.AAC_320)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.amoledBlack,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column {
                Text(
                    text = stringResource(R.string.label_advanced_options),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (isAudioOnly) {
                        "${settings.effectiveAudioQuality.label} · 48 kHz Stereo · Soft Limiter"
                    } else {
                        "${resolvedConfig.codecDisplayLabel} · ${Formatters.formatBitrateMbps(resolvedConfig.bitrateBps)} · ${settings.framePacingMode.shortLabel}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!isAudioOnly) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = palette.surfaceCard,
                    border = BorderStroke(1.dp, palette.outlineHairline)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(15.dp)
                    ) {
                        ControlSectionHeader(
                            icon = Icons.Rounded.Memory,
                            title = stringResource(R.string.label_encoder),
                            badge = "${resolvedConfig.codecDisplayLabel} (${resolvedConfig.codecName.substringAfterLast('.').ifBlank { "active" }})"
                        )
                        SegmentedPillRow(
                            options = codecOptions,
                            selected = if (settings.codecPreference in codecOptions) settings.codecPreference else CodecPreference.AUTO,
                            enabled = !isLocked,
                            labelProvider = { it.shortLabel },
                            tagPrefix = "codec_option",
                            onSelect = onSelectCodec
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

                        ControlSectionHeader(
                            icon = Icons.Rounded.HighQuality,
                            title = stringResource(R.string.label_quality),
                            badge = Formatters.formatBitrateMbps(resolvedConfig.bitrateBps)
                        )
                        SegmentedPillRow(
                            options = BitrateQuality.entries,
                            selected = settings.bitrateQuality,
                            enabled = !isLocked,
                            labelProvider = { it.label },
                            tagPrefix = "quality_option",
                            onSelect = onSelectQuality
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

                        ControlSectionHeader(
                            icon = Icons.Rounded.Speed,
                            title = stringResource(R.string.label_pacing_engine),
                            badge = settings.framePacingMode.shortLabel
                        )
                        SegmentedPillRow(
                            options = FramePacingMode.entries,
                            selected = settings.framePacingMode,
                            enabled = !isLocked,
                            labelProvider = { it.label },
                            tagPrefix = "pacing_option",
                            onSelect = onSelectFramePacing
                        )
                        Text(
                            text = settings.framePacingMode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

                        StudioToggleRow(
                            title = stringResource(R.string.label_gpu_clarity),
                            subtitle = stringResource(R.string.desc_gpu_clarity),
                            checked = settings.gpuSharpnessBoost,
                            enabled = !isLocked,
                            tag = "gpu_sharpness_switch",
                            onCheckedChange = onToggleGpuSharpness
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

                        ControlSectionHeader(
                            icon = Icons.Rounded.ScreenRotation,
                            title = stringResource(R.string.label_orientation),
                            badge = "${resolvedConfig.width}×${resolvedConfig.height}"
                        )
                        SegmentedPillRow(
                            options = OrientationOption.entries,
                            selected = settings.orientation,
                            enabled = !isLocked,
                            labelProvider = { it.label },
                            tagPrefix = "orientation_option",
                            onSelect = onSelectOrientation
                        )
                    }
                }
            }

            // Dual-Channel Audio Mastering & Gain Mixer Card
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, palette.outlineHairline)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    ControlSectionHeader(
                        icon = Icons.Rounded.GraphicEq,
                        title = stringResource(R.string.label_audio_format),
                        badge = settings.effectiveAudioQuality.label
                    )
                    SegmentedPillRow(
                        options = audioQualityOptions,
                        selected = if (settings.effectiveAudioQuality in audioQualityOptions) {
                            settings.effectiveAudioQuality
                        } else {
                            AudioQualityOption.AAC_320
                        },
                        enabled = !isLocked,
                        labelProvider = { it.shortLabel },
                        tagPrefix = "sheet_audio_quality",
                        onSelect = onSelectAudioQuality
                    )

                    HorizontalDivider(color = palette.outlineSubtle)

                    ControlSectionHeader(
                        icon = Icons.Rounded.Tune,
                        title = stringResource(R.string.label_audio_mixer),
                        badge = "Tanh Limiter"
                    )

                    GainSliderRow(
                        label = stringResource(R.string.label_internal_gain),
                        value = settings.internalGain,
                        enabled = !isLocked,
                        tag = "internal_gain_slider",
                        onValueChange = onChangeInternalGain
                    )
                    GainSliderRow(
                        label = stringResource(R.string.label_mic_gain),
                        value = settings.micGain,
                        enabled = !isLocked,
                        tag = "mic_gain_slider",
                        onValueChange = onChangeMicGain
                    )
                }
            }

            // Session Behavior Card
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, palette.outlineHairline)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    ControlSectionHeader(
                        icon = Icons.Rounded.Timer,
                        title = stringResource(R.string.label_countdown),
                        badge = settings.countdown.label
                    )
                    SegmentedPillRow(
                        options = CountdownOption.entries,
                        selected = settings.countdown,
                        enabled = !isLocked,
                        labelProvider = { it.label },
                        tagPrefix = "countdown_option",
                        onSelect = onSelectCountdown
                    )

                    HorizontalDivider(color = palette.outlineSubtle)

                    StudioToggleRow(
                        title = stringResource(R.string.label_auto_minimize),
                        subtitle = stringResource(R.string.desc_auto_minimize),
                        checked = settings.autoMinimizeOnStart,
                        enabled = !isLocked,
                        tag = "auto_minimize_switch",
                        onCheckedChange = onToggleAutoMinimize
                    )
                }
            }

            // Battery & Storage Health Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = onOpenBatterySettings,
                    shape = RoundedCornerShape(16.dp),
                    color = palette.surfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (hardwareProfile.isBatteryUnrestricted) palette.studioEmerald.copy(alpha = 0.4f)
                        else palette.studioAmber.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("battery_status_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BatteryChargingFull,
                            contentDescription = null,
                            tint = if (hardwareProfile.isBatteryUnrestricted) palette.studioEmerald else palette.studioAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (hardwareProfile.isBatteryUnrestricted) R.string.battery_status_unrestricted
                                else R.string.battery_status_restricted
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (hardwareProfile.isBatteryUnrestricted) palette.studioEmerald else palette.studioAmber,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (hardwareProfile.freeStorageBytes > 0L) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = palette.surfaceCard,
                        border = BorderStroke(1.dp, palette.outlineHairline),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = Formatters.formatFileSize(hardwareProfile.freeStorageBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GainSliderRow(
    label: String,
    value: Float,
    enabled: Boolean,
    tag: String,
    onValueChange: (Float) -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val pct = (value * 100f).roundToInt()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelMedium,
                color = if (pct > 115) palette.studioAmber else palette.opticalCyan
            )
        }
        Slider(
            value = value.coerceIn(0f, 1.5f),
            onValueChange = { onValueChange((it * 20f).roundToInt() / 20f) },
            valueRange = 0f..1.5f,
            enabled = enabled,
            modifier = Modifier.testTag(tag),
            colors = SliderDefaults.colors(
                thumbColor = palette.opticalWhite,
                activeTrackColor = palette.opticalCyan,
                inactiveTrackColor = palette.outlineHairline
            )
        )
    }
}

@Composable
private fun StudioToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.testTag(tag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onOpticalWhite,
                checkedTrackColor = palette.opticalWhite,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = palette.surfaceElevated
            )
        )
    }
}
