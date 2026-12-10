package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AudioQualityOption
import com.example.model.AudioSourceOption
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.CountdownOption
import com.example.model.FpsOption
import com.example.model.FramePacingMode
import com.example.model.HardwareProfile
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.RecordingState
import com.example.model.ResolutionOption
import com.example.model.ResolvedEncoderConfig
import com.example.model.StudioPreset
import com.example.ui.theme.OpticRecThemeTokens
import kotlin.math.max
import kotlin.math.min

@Composable
fun CaptureScreen(
    settings: RecordingSettings,
    hardwareProfile: HardwareProfile,
    resolvedConfig: ResolvedEncoderConfig,
    recordingState: RecordingState,
    onApplyPreset: (StudioPreset) -> Unit,
    onSelectCaptureMode: (CaptureMode) -> Unit,
    onSelectResolution: (ResolutionOption) -> Unit,
    onSelectOrientation: (OrientationOption) -> Unit,
    onSelectAudioSource: (AudioSourceOption) -> Unit,
    onSelectAudioQuality: (AudioQualityOption) -> Unit,
    onChangeInternalGain: (Float) -> Unit,
    onChangeMicGain: (Float) -> Unit,
    onSelectFps: (FpsOption) -> Unit,
    onSelectCodec: (CodecPreference) -> Unit,
    onSelectQuality: (BitrateQuality) -> Unit,
    onSelectFramePacing: (FramePacingMode) -> Unit,
    onToggleGpuSharpness: (Boolean) -> Unit,
    onSelectCountdown: (CountdownOption) -> Unit,
    onToggleAutoMinimize: (Boolean) -> Unit,
    onStartCaptureClick: () -> Unit,
    onStopCaptureClick: () -> Unit,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onCancelCountdownClick: () -> Unit,
    onOpenHardwareSheet: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    val isLocked = recordingState !is RecordingState.Idle && recordingState !is RecordingState.Error
    val isAudioOnlyMode = settings.captureMode == CaptureMode.AUDIO_ONLY
    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }

    val cardBorderBrush = remember(palette) {
        Brush.verticalGradient(listOf(palette.outlineHighlight.copy(alpha = 0.78f), palette.outlineHairline))
    }

    val activePreset = remember(settings) {
        StudioPreset.entries.firstOrNull { settings == settings.withPreset(it) }
    }

    val panelHz = max(hardwareProfile.currentRefreshRateHz, hardwareProfile.maxRefreshRateHz)
    val fpsOptions = remember(panelHz) {
        when {
            panelHz >= 115 -> listOf(FpsOption.AUTO, FpsOption.FPS_60, FpsOption.FPS_90, FpsOption.FPS_120)
            panelHz >= 85 -> listOf(FpsOption.AUTO, FpsOption.FPS_60, FpsOption.FPS_90)
            else -> listOf(FpsOption.AUTO, FpsOption.FPS_60)
        }
    }
    val effectiveSelectedFps = if (settings.fpsOption in fpsOptions) settings.fpsOption else FpsOption.AUTO

    val shortEdge = min(hardwareProfile.nativeWidth, hardwareProfile.nativeHeight)
    val resolutionOptions = remember(shortEdge) {
        when {
            shortEdge > 1080 -> listOf(ResolutionOption.NATIVE_FULL, ResolutionOption.FHD_1080, ResolutionOption.HD_720)
            shortEdge > 720 -> listOf(ResolutionOption.NATIVE_FULL, ResolutionOption.HD_720, ResolutionOption.SD_540)
            else -> listOf(ResolutionOption.NATIVE_FULL, ResolutionOption.SD_540)
        }
    }
    val effectiveSelectedRes = if (settings.resolution in resolutionOptions) settings.resolution else ResolutionOption.NATIVE_FULL

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.amoledBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(top = 8.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StudioHeaderBar(
                isAudioOnlyMode = isAudioOnlyMode,
                settings = settings,
                resolvedConfig = resolvedConfig,
                onOpenHardwareSheet = onOpenHardwareSheet,
                onOpenSettingsSheet = { showSettingsSheet = true }
            )

            // 1-Tap Pro Studio Presets
            StudioPresetStrip(
                enabled = !isLocked,
                activePreset = activePreset,
                onSelectPreset = onApplyPreset,
                modifier = Modifier.alpha(if (isLocked) 0.45f else 1f)
            )

            // 1-Tap Screen / Audio-Only Mode Switcher
            CaptureModeSwitcher(
                selected = settings.captureMode,
                enabled = !isLocked,
                onSelect = onSelectCaptureMode,
                modifier = Modifier.alpha(if (isLocked) 0.45f else 1f)
            )

            AnimatedVisibility(visible = !hardwareProfile.isBatteryUnrestricted && !isLocked) {
                BatteryProtectionBanner(onClick = onOpenBatterySettings)
            }

            AmoledShutterStage(
                recordingState = recordingState,
                hardwareProfile = hardwareProfile,
                resolvedConfig = resolvedConfig,
                settings = settings,
                onStartClick = onStartCaptureClick,
                onStopClick = onStopCaptureClick,
                onPauseClick = onPauseClick,
                onResumeClick = onResumeClick,
                onCancelCountdownClick = onCancelCountdownClick,
                onOpenHardwareSheet = onOpenHardwareSheet
            )

            // Adaptive Studio Control Deck
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, cardBorderBrush),
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isLocked) 0.42f else 1f)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(13.dp)
                ) {
                    if (isAudioOnlyMode) {
                        val effectiveAudio = settings.effectiveAudioSource
                        val effectiveQuality = settings.effectiveAudioQuality
                        ControlSectionHeader(
                            icon = Icons.Rounded.GraphicEq,
                            title = stringResource(R.string.label_audio_source),
                            badge = "${effectiveAudio.shortLabel} · 48 kHz Stereo"
                        )
                        AudioSourceGrid(
                            selected = effectiveAudio,
                            enabled = !isLocked,
                            supportsInternalAudio = hardwareProfile.supportsInternalAudio,
                            includeMute = false,
                            onSelect = onSelectAudioSource
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

                        ControlSectionHeader(
                            icon = Icons.Rounded.HighQuality,
                            title = stringResource(R.string.label_audio_format),
                            badge = effectiveQuality.label
                        )
                        SegmentedPillRow(
                            options = AudioQualityOption.entries,
                            selected = effectiveQuality,
                            enabled = !isLocked,
                            labelProvider = { it.shortLabel },
                            tagPrefix = "audio_quality_option",
                            onSelect = onSelectAudioQuality
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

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
                            tagPrefix = "audio_countdown_option",
                            onSelect = onSelectCountdown
                        )

                        EngineFooterStrip(
                            isHardwareActive = true,
                            summaryText = "Gain Mixer · Int ${(settings.internalGain * 100).toInt()}% / Mic ${(settings.micGain * 100).toInt()}% · Music/OpticRec",
                            enabled = !isLocked,
                            tag = "audio_summary_row",
                            onClick = { showSettingsSheet = true }
                        )
                    } else {
                        ControlSectionHeader(
                            icon = Icons.Rounded.Speed,
                            title = stringResource(R.string.label_frame_rate),
                            badge = if (effectiveSelectedFps == FpsOption.AUTO) {
                                "${resolvedConfig.fps} FPS · $panelHz Hz"
                            } else {
                                "${resolvedConfig.fps} FPS target"
                            }
                        )
                        SegmentedPillRow(
                            options = fpsOptions,
                            selected = effectiveSelectedFps,
                            enabled = !isLocked,
                            labelProvider = { opt ->
                                if (fpsOptions.size >= 4 && opt != FpsOption.AUTO) {
                                    opt.targetFps?.toString() ?: opt.label
                                } else {
                                    opt.label
                                }
                            },
                            tagPrefix = "fps_option",
                            onSelect = onSelectFps
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

                        ControlSectionHeader(
                            icon = Icons.Rounded.GraphicEq,
                            title = stringResource(R.string.label_audio_source),
                            badge = if (settings.audioSource == AudioSourceOption.MUTE) {
                                "Silent"
                            } else {
                                "${settings.audioSource.shortLabel} · ${settings.effectiveAudioQuality.shortLabel} Stereo"
                            }
                        )
                        AudioSourceGrid(
                            selected = settings.audioSource,
                            enabled = !isLocked,
                            supportsInternalAudio = hardwareProfile.supportsInternalAudio,
                            includeMute = true,
                            onSelect = onSelectAudioSource
                        )

                        HorizontalDivider(color = palette.outlineSubtle)

                        ControlSectionHeader(
                            icon = Icons.Rounded.AspectRatio,
                            title = stringResource(R.string.label_resolution),
                            badge = "${resolvedConfig.width}×${resolvedConfig.height} · ${Formatters.formatBitrateMbps(resolvedConfig.bitrateBps)}"
                        )
                        SegmentedPillRow(
                            options = resolutionOptions,
                            selected = effectiveSelectedRes,
                            enabled = !isLocked,
                            labelProvider = { opt ->
                                if (opt == ResolutionOption.NATIVE_FULL && resolvedConfig.isDownscaledByHardwareLimit) {
                                    "Max HW"
                                } else {
                                    opt.shortLabel
                                }
                            },
                            tagPrefix = "res_option",
                            onSelect = onSelectResolution
                        )

                        val gpuTag = if (settings.gpuSharpnessBoost) " · Sharp" else ""
                        EngineFooterStrip(
                            isHardwareActive = resolvedConfig.isHardwareAccelerated,
                            summaryText = "${resolvedConfig.codecDisplayLabel} · ${settings.framePacingMode.shortLabel}$gpuTag · ${settings.bitrateQuality.label} · ${settings.countdown.label}",
                            enabled = !isLocked,
                            tag = "encoding_summary_row",
                            onClick = { showSettingsSheet = true }
                        )
                    }
                }
            }
        }
    }

    if (showSettingsSheet) {
        StudioSettingsSheet(
            settings = settings,
            hardwareProfile = hardwareProfile,
            resolvedConfig = resolvedConfig,
            isLocked = isLocked,
            onSelectCodec = onSelectCodec,
            onSelectQuality = onSelectQuality,
            onSelectFramePacing = onSelectFramePacing,
            onToggleGpuSharpness = onToggleGpuSharpness,
            onSelectAudioQuality = onSelectAudioQuality,
            onChangeInternalGain = onChangeInternalGain,
            onChangeMicGain = onChangeMicGain,
            onSelectOrientation = onSelectOrientation,
            onSelectCountdown = onSelectCountdown,
            onToggleAutoMinimize = onToggleAutoMinimize,
            onOpenBatterySettings = {
                showSettingsSheet = false
                onOpenBatterySettings()
            },
            onDismiss = { showSettingsSheet = false }
        )
    }
}

@Composable
private fun EngineFooterStrip(
    isHardwareActive: Boolean,
    summaryText: String,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = palette.surfacePitch,
        border = BorderStroke(1.dp, palette.outlineSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isHardwareActive) palette.studioEmerald else palette.studioAmber)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = stringResource(R.string.label_advanced_options),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun StudioHeaderBar(
    isAudioOnlyMode: Boolean,
    settings: RecordingSettings,
    resolvedConfig: ResolvedEncoderConfig,
    onOpenHardwareSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(palette.recordCrimson)
                )
                Spacer(modifier = Modifier.width(9.dp))
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(
                            if (isAudioOnlyMode || resolvedConfig.isHardwareAccelerated) palette.studioEmerald else palette.studioAmber
                        )
                )
                Spacer(modifier = Modifier.width(6.dp))
                val statusSubtitle = if (isAudioOnlyMode) {
                    "${settings.effectiveAudioQuality.label} · 48 kHz Stereo"
                } else {
                    val pipelineTag = when {
                        settings.framePacingMode == FramePacingMode.CFR_SYNC_LOCK -> "GLES 3.0 CFR"
                        settings.gpuSharpnessBoost -> "GLES 3.0 Sharp"
                        !resolvedConfig.isDirectZeroCopy -> "90° HW Pipeline"
                        else -> "Zero-Copy Surface"
                    }
                    "${resolvedConfig.codecDisplayLabel} · $pipelineTag"
                }
                Text(
                    text = statusSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                onClick = onOpenHardwareSheet,
                shape = CircleShape,
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, palette.outlineHairline),
                modifier = Modifier
                    .size(48.dp)
                    .testTag("hardware_badge_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = stringResource(R.string.hw_sheet_title),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Surface(
                onClick = onOpenSettingsSheet,
                shape = CircleShape,
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, palette.outlineHairline),
                modifier = Modifier
                    .size(48.dp)
                    .testTag("toggle_advanced_options")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = stringResource(R.string.label_advanced_options),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun BatteryProtectionBanner(onClick: () -> Unit) {
    val palette = OpticRecThemeTokens.palette
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = palette.studioAmberContainer.copy(alpha = 0.58f),
        border = BorderStroke(1.dp, palette.studioAmber.copy(alpha = 0.38f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("battery_protection_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.BatteryChargingFull,
                contentDescription = null,
                tint = palette.studioAmber,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.battery_warning_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.battery_warning_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Open battery settings",
                tint = palette.studioAmber,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
