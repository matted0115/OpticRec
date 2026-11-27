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
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.CountdownOption
import com.example.model.HardwareProfile
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.ResolvedEncoderConfig
import com.example.ui.theme.AmoledBlack
import com.example.ui.theme.OnOpticalWhite
import com.example.ui.theme.OpticalWhite
import com.example.ui.theme.OutlineHairline
import com.example.ui.theme.OutlineSubtle
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.theme.SurfaceCard
import com.example.ui.theme.SurfaceElevated

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioSettingsSheet(
    settings: RecordingSettings,
    hardwareProfile: HardwareProfile,
    resolvedConfig: ResolvedEncoderConfig,
    isLocked: Boolean,
    onSelectCodec: (CodecPreference) -> Unit,
    onSelectQuality: (BitrateQuality) -> Unit,
    onSelectOrientation: (OrientationOption) -> Unit,
    onSelectCountdown: (CountdownOption) -> Unit,
    onToggleAutoMinimize: (Boolean) -> Unit,
    onOpenBatterySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isAudioOnly = settings.captureMode == CaptureMode.AUDIO_ONLY

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AmoledBlack,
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
                        "M4A AAC-LC · 48 kHz Stereo · 320 kbps"
                    } else {
                        "${resolvedConfig.codecDisplayLabel} · ${Formatters.formatBitrateMbps(resolvedConfig.bitrateBps)} · 320 kbps Stereo"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Surface(
                shape = RoundedCornerShape(24.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, OutlineHairline)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (!isAudioOnly) {
                        ControlSectionHeader(
                            icon = Icons.Rounded.Memory,
                            title = stringResource(R.string.label_encoder),
                            badge = "${resolvedConfig.codecDisplayLabel} (${resolvedConfig.codecName.substringAfterLast('.').ifBlank { "active" }})"
                        )
                        SegmentedPillRow(
                            options = CodecPreference.entries,
                            selected = settings.codecPreference,
                            enabled = !isLocked,
                            labelProvider = { it.shortLabel },
                            tagPrefix = "codec_option",
                            onSelect = onSelectCodec
                        )

                        HorizontalDivider(color = OutlineSubtle)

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

                        HorizontalDivider(color = OutlineSubtle)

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

                        HorizontalDivider(color = OutlineSubtle)
                    }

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

                    HorizontalDivider(color = OutlineSubtle)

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
                                text = stringResource(R.string.label_auto_minimize),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.desc_auto_minimize),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.autoMinimizeOnStart,
                            onCheckedChange = onToggleAutoMinimize,
                            enabled = !isLocked,
                            modifier = Modifier.testTag("auto_minimize_switch"),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = OnOpticalWhite,
                                checkedTrackColor = OpticalWhite,
                                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                uncheckedTrackColor = SurfaceElevated
                            )
                        )
                    }
                }
            }

            // Battery & Storage Protection Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = onOpenBatterySettings,
                    shape = RoundedCornerShape(16.dp),
                    color = SurfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (hardwareProfile.isBatteryUnrestricted) {
                            StudioEmerald.copy(alpha = 0.4f)
                        } else {
                            StudioAmber.copy(alpha = 0.5f)
                        }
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
                            tint = if (hardwareProfile.isBatteryUnrestricted) StudioEmerald else StudioAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (hardwareProfile.isBatteryUnrestricted) {
                                    R.string.battery_status_unrestricted
                                } else {
                                    R.string.battery_status_restricted
                                }
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (hardwareProfile.isBatteryUnrestricted) StudioEmerald else StudioAmber,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (hardwareProfile.freeStorageBytes > 0L) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = SurfaceCard,
                        border = BorderStroke(1.dp, OutlineHairline),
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
