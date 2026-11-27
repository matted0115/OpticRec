package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AudioSourceOption
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.CountdownOption
import com.example.model.FpsOption
import com.example.model.HardwareProfile
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.RecordingState
import com.example.model.ResolutionOption
import com.example.model.ResolvedEncoderConfig
import com.example.ui.theme.AmoledBlack
import com.example.ui.theme.OpticalWhite
import com.example.ui.theme.OutlineHairline
import com.example.ui.theme.OutlineHighlight
import com.example.ui.theme.OutlineSubtle
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.RecordCrimsonContainer
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.StudioAmberContainer
import com.example.ui.theme.StudioEmerald
import com.example.ui.theme.StudioEmeraldContainer
import com.example.ui.theme.SurfaceBright
import com.example.ui.theme.SurfaceCard
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfacePitch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Composable
fun CaptureScreen(
    settings: RecordingSettings,
    hardwareProfile: HardwareProfile,
    resolvedConfig: ResolvedEncoderConfig,
    recordingState: RecordingState,
    onSelectCaptureMode: (CaptureMode) -> Unit,
    onSelectResolution: (ResolutionOption) -> Unit,
    onSelectOrientation: (OrientationOption) -> Unit,
    onSelectAudioSource: (AudioSourceOption) -> Unit,
    onSelectFps: (FpsOption) -> Unit,
    onSelectCodec: (CodecPreference) -> Unit,
    onSelectQuality: (BitrateQuality) -> Unit,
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
    val isLocked = recordingState !is RecordingState.Idle && recordingState !is RecordingState.Error
    val isAudioOnlyMode = settings.captureMode == CaptureMode.AUDIO_ONLY
    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }

    val cardBorderBrush = remember {
        Brush.verticalGradient(listOf(OutlineHighlight.copy(alpha = 0.78f), OutlineHairline))
    }

    val panelHz = max(hardwareProfile.currentRefreshRateHz, hardwareProfile.maxRefreshRateHz)
    val fpsOptions = remember(panelHz) {
        when {
            panelHz >= 115 -> listOf(FpsOption.AUTO, FpsOption.FPS_60, FpsOption.FPS_90, FpsOption.FPS_120)
            panelHz >= 85 -> listOf(FpsOption.AUTO, FpsOption.FPS_60, FpsOption.FPS_90)
            else -> listOf(FpsOption.AUTO, FpsOption.FPS_60)
        }
    }
    val effectiveSelectedFps = if (settings.fpsOption in fpsOptions) {
        settings.fpsOption
    } else {
        FpsOption.AUTO
    }

    val shortEdge = min(hardwareProfile.nativeWidth, hardwareProfile.nativeHeight)
    val resolutionOptions = remember(shortEdge) {
        when {
            shortEdge > 1080 -> listOf(ResolutionOption.NATIVE_FULL, ResolutionOption.FHD_1080, ResolutionOption.HD_720)
            shortEdge > 720 -> listOf(ResolutionOption.NATIVE_FULL, ResolutionOption.HD_720, ResolutionOption.SD_540)
            else -> listOf(ResolutionOption.NATIVE_FULL, ResolutionOption.SD_540)
        }
    }
    val effectiveSelectedRes = if (settings.resolution in resolutionOptions) {
        settings.resolution
    } else {
        ResolutionOption.NATIVE_FULL
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AmoledBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Minimal, High-Craft Pro-Camera Top Bar
            StudioHeaderBar(
                isAudioOnlyMode = isAudioOnlyMode,
                resolvedConfig = resolvedConfig,
                onOpenHardwareSheet = onOpenHardwareSheet,
                onOpenSettingsSheet = { showSettingsSheet = true }
            )

            // Straightforward 1-Tap Screen / Audio-Only Mode Switcher
            CaptureModeSwitcher(
                selected = settings.captureMode,
                enabled = !isLocked,
                onSelect = onSelectCaptureMode,
                modifier = Modifier.alpha(if (isLocked) 0.45f else 1f)
            )

            // Compact Battery Protection Banner (auto-hides once Unrestricted)
            AnimatedVisibility(visible = !hardwareProfile.isBatteryUnrestricted && !isLocked) {
                BatteryProtectionBanner(onClick = onOpenBatterySettings)
            }

            // Open AMOLED Pro-Camera Shutter Stage (0% idle GPU animation overhead)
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

            // Adaptive Control Deck — shows ONLY controls relevant to Screen or Audio-Only mode
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, cardBorderBrush),
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isLocked) 0.42f else 1f)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (isAudioOnlyMode) {
                        val effectiveAudio = settings.effectiveAudioSource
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

                        HorizontalDivider(color = OutlineSubtle)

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

                        // Studio Audio Format Summary Strip
                        Surface(
                            onClick = { showSettingsSheet = true },
                            enabled = !isLocked,
                            shape = RoundedCornerShape(16.dp),
                            color = SurfacePitch,
                            border = BorderStroke(1.dp, OutlineSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("audio_summary_row")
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
                                            .background(StudioEmerald)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "M4A AAC-LC · 320 kbps · Music/OpticRec",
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

                        HorizontalDivider(color = OutlineSubtle)

                        ControlSectionHeader(
                            icon = Icons.Rounded.GraphicEq,
                            title = stringResource(R.string.label_audio_source),
                            badge = if (settings.audioSource == AudioSourceOption.MUTE) {
                                "Silent"
                            } else {
                                "${settings.audioSource.shortLabel} · 320k Stereo"
                            }
                        )
                        AudioSourceGrid(
                            selected = settings.audioSource,
                            enabled = !isLocked,
                            supportsInternalAudio = hardwareProfile.supportsInternalAudio,
                            includeMute = true,
                            onSelect = onSelectAudioSource
                        )

                        HorizontalDivider(color = OutlineSubtle)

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

                        // Compact 1-tap Encoding & Studio Settings Footer Strip
                        Surface(
                            onClick = { showSettingsSheet = true },
                            enabled = !isLocked,
                            shape = RoundedCornerShape(16.dp),
                            color = SurfacePitch,
                            border = BorderStroke(1.dp, OutlineSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("encoding_summary_row")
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
                                            .background(if (resolvedConfig.isHardwareAccelerated) StudioEmerald else StudioAmber)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${resolvedConfig.codecDisplayLabel} · ${settings.bitrateQuality.label} · ${settings.countdown.label} timer",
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
private fun StudioHeaderBar(
    isAudioOnlyMode: Boolean,
    resolvedConfig: ResolvedEncoderConfig,
    onOpenHardwareSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit
) {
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
                        .background(RecordCrimson)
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
                            if (isAudioOnlyMode || resolvedConfig.isHardwareAccelerated) StudioEmerald else StudioAmber
                        )
                )
                Spacer(modifier = Modifier.width(6.dp))
                val statusSubtitle = if (isAudioOnlyMode) {
                    "M4A Audio · 48 kHz Stereo · 320 kbps"
                } else {
                    val pipelineTag = if (resolvedConfig.isDirectZeroCopy) "Zero-Copy" else "90° HW"
                    "${resolvedConfig.codecDisplayLabel} · ${resolvedConfig.fps} FPS · $pipelineTag"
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
                color = SurfaceCard,
                border = BorderStroke(1.dp, OutlineHairline),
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
                color = SurfaceCard,
                border = BorderStroke(1.dp, OutlineHairline),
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
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = StudioAmberContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, StudioAmber.copy(alpha = 0.35f)),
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
                tint = StudioAmber,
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
                tint = StudioAmber,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Only composed while actively recording so idle screens consume 0% GPU animation frames.
 */
@Composable
private fun ActiveRecordingAura(modifier: Modifier = Modifier) {
    val pulseTransition = rememberInfiniteTransition(label = "rec_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.14f,
        targetValue = 0.32f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )
    Box(
        modifier = modifier.drawBehind {
            val radius = size.minDimension * 0.68f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(RecordCrimson.copy(alpha = pulseAlpha), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.57f),
                    radius = radius
                ),
                center = Offset(size.width * 0.5f, size.height * 0.57f),
                radius = radius
            )
        }
    )
}

@Composable
private fun AmoledShutterStage(
    recordingState: RecordingState,
    hardwareProfile: HardwareProfile,
    resolvedConfig: ResolvedEncoderConfig,
    settings: RecordingSettings,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onCancelCountdownClick: () -> Unit,
    onOpenHardwareSheet: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val isRecording = recordingState is RecordingState.Recording
    val isPaused = (recordingState as? RecordingState.Recording)?.isPaused == true
    val isCountdown = recordingState is RecordingState.Countdown
    val isFinalizing = recordingState is RecordingState.Finalizing
    val isAudioMode = (recordingState as? RecordingState.Recording)?.isAudioOnly
        ?: (settings.captureMode == CaptureMode.AUDIO_ONLY)

    val innerSize by animateDpAsState(
        targetValue = if (isRecording) 34.dp else 66.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "shutter_inner_size"
    )

    val innerCorner by animateDpAsState(
        targetValue = if (isRecording) 10.dp else 33.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "shutter_inner_corner"
    )

    val ringBorderColor by animateColorAsState(
        targetValue = when {
            isPaused -> StudioAmber
            isRecording -> RecordCrimson
            else -> OpticalWhite
        },
        label = "ring_border"
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        if (isRecording && !isPaused) {
            ActiveRecordingAura(modifier = Modifier.matchParentSize())
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (!isRecording || isPaused) {
                        val radius = size.minDimension * 0.66f
                        val tint = if (isPaused) StudioAmber else OpticalWhite
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(tint.copy(alpha = 0.055f), Color.Transparent),
                                center = Offset(size.width * 0.5f, size.height * 0.57f),
                                radius = radius
                            ),
                            center = Offset(size.width * 0.5f, size.height * 0.57f),
                            radius = radius
                        )
                    }
                }
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val statusText = when {
                isCountdown -> stringResource(R.string.status_countdown)
                isFinalizing -> stringResource(
                    if (isAudioMode) R.string.status_finalizing_audio else R.string.status_finalizing
                )
                isPaused -> stringResource(R.string.status_paused)
                isRecording -> stringResource(R.string.status_recording)
                else -> stringResource(R.string.status_ready)
            }
            val statusBg = when {
                isPaused -> StudioAmberContainer
                isRecording -> RecordCrimsonContainer
                else -> SurfaceCard
            }
            val statusFg = when {
                isPaused -> StudioAmber
                isRecording -> RecordCrimson
                else -> MaterialTheme.colorScheme.onSurface
            }
            val statusDotColor = when {
                isPaused -> StudioAmber
                isRecording -> RecordCrimson
                else -> StudioEmerald
            }

            Surface(
                shape = RoundedCornerShape(50),
                color = statusBg,
                border = BorderStroke(
                    1.dp,
                    if (isRecording || isPaused) statusFg.copy(alpha = 0.35f) else OutlineHairline
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusDotColor)
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusFg
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            when (recordingState) {
                is RecordingState.Recording -> {
                    Text(
                        text = Formatters.formatLiveTimecode(recordingState.elapsedMs),
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val liveTelemetry = if (recordingState.isAudioOnly) {
                        "${recordingState.activeCodecLabel} · ${recordingState.activeAudioLabel} · ${Formatters.formatFileSize(recordingState.estimatedBytes)}"
                    } else {
                        val shownFps = if (recordingState.measuredFps > 0) {
                            recordingState.measuredFps
                        } else {
                            recordingState.activeFps
                        }
                        "${recordingState.activeWidth}×${recordingState.activeHeight} · $shownFps FPS · ${Formatters.formatFileSize(recordingState.estimatedBytes)}"
                    }
                    val telemetryColor = when {
                        recordingState.isAudioOnly -> StudioEmerald
                        (if (recordingState.measuredFps > 0) recordingState.measuredFps else recordingState.activeFps) >= 55 -> StudioEmerald
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = SurfaceCard,
                        border = BorderStroke(1.dp, OutlineHairline)
                    ) {
                        Text(
                            text = liveTelemetry,
                            style = MaterialTheme.typography.labelSmall,
                            color = telemetryColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                    if (recordingState.isAudioOnly || recordingState.activeAudioLabel != AudioSourceOption.MUTE.shortLabel) {
                        Spacer(modifier = Modifier.height(10.dp))
                        LiveAudioLevelMeter(
                            level = recordingState.audioLevel,
                            isPaused = recordingState.isPaused
                        )
                    }
                }
                is RecordingState.Countdown -> {
                    Text(
                        text = recordingState.secondsRemaining.toString(),
                        style = MaterialTheme.typography.displayLarge,
                        color = OpticalWhite
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isAudioMode) {
                            "M4A Audio · ${settings.effectiveAudioSource.shortLabel} · 320 kbps Stereo"
                        } else {
                            "${resolvedConfig.width}×${resolvedConfig.height} · ${resolvedConfig.fps} FPS · ${resolvedConfig.codecDisplayLabel}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is RecordingState.Finalizing -> {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(vertical = 8.dp)
                            .size(34.dp),
                        color = OpticalWhite,
                        strokeWidth = 3.dp
                    )
                    Text(
                        text = if (isAudioMode) "Saving to Music/OpticRec…" else "Saving to Movies/OpticRec…",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    if (isAudioMode) {
                        // Clean, focused Audio-Only Hero Readout
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "M4A Stereo",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = StudioEmeraldContainer,
                                border = BorderStroke(1.dp, StudioEmerald.copy(alpha = 0.4f))
                            ) {
                                Text(
                                    text = "320 kbps",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioEmerald,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(7.dp))

                        Surface(
                            shape = RoundedCornerShape(50),
                            color = SurfaceCard,
                            border = BorderStroke(1.dp, OutlineHairline)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(StudioEmerald)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "48 kHz AAC-LC · ${settings.effectiveAudioSource.label} · Audio Only",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        val isExactNative =
                            (resolvedConfig.width == hardwareProfile.nativeWidth &&
                                resolvedConfig.height == hardwareProfile.nativeHeight) ||
                            (resolvedConfig.width == hardwareProfile.nativeHeight &&
                                resolvedConfig.height == hardwareProfile.nativeWidth)
                        val displayHz = max(hardwareProfile.currentRefreshRateHz, hardwareProfile.maxRefreshRateHz)

                        // True per-device capture resolution + 1:1 / Hz badge
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "${resolvedConfig.width} × ${resolvedConfig.height}",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isExactNative) StudioEmeraldContainer else SurfaceElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (isExactNative) StudioEmerald.copy(alpha = 0.4f) else OutlineHairline
                                )
                            ) {
                                Text(
                                    text = if (isExactNative) "1:1 · ${displayHz}Hz" else "${displayHz}Hz",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isExactNative) StudioEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(7.dp))

                        Surface(
                            onClick = onOpenHardwareSheet,
                            shape = RoundedCornerShape(50),
                            color = SurfaceCard,
                            border = BorderStroke(1.dp, OutlineHairline)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (resolvedConfig.isHardwareAccelerated) StudioEmerald else StudioAmber)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${resolvedConfig.fps} FPS · ${resolvedConfig.codecDisplayLabel} · ${Formatters.formatBitrateMbps(resolvedConfig.bitrateBps)} · ${settings.audioSource.shortLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (resolvedConfig.isDownscaledByHardwareLimit) {
                            Spacer(modifier = Modifier.height(5.dp))
                            Text(
                                text = "Screen ${hardwareProfile.nativeWidth}×${hardwareProfile.nativeHeight} · HW Encoder Ceiling",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioAmber.copy(alpha = 0.9f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                AnimatedVisibility(visible = isRecording) {
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (isPaused) onResumeClick() else onPauseClick()
                        },
                        shape = CircleShape,
                        color = SurfaceElevated,
                        border = BorderStroke(1.dp, OutlineHighlight),
                        modifier = Modifier
                            .size(58.dp)
                            .testTag("pause_resume_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = stringResource(
                                    if (isPaused) R.string.action_resume else R.string.action_pause
                                ),
                                tint = if (isPaused) StudioAmber else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }

                val shutterDesc = when {
                    isCountdown -> stringResource(R.string.action_cancel_countdown)
                    isRecording -> stringResource(R.string.action_stop_recording)
                    else -> stringResource(R.string.action_start_recording)
                }
                Box(
                    modifier = Modifier
                        .size(126.dp)
                        .drawBehind {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val outerR = size.minDimension / 2f - 1.dp.toPx()
                            val innerTickR = outerR - 5.dp.toPx()
                            val tickColor = if (isRecording) {
                                RecordCrimson.copy(alpha = 0.60f)
                            } else {
                                OutlineHighlight.copy(alpha = 0.85f)
                            }
                            for (i in 0 until 48) {
                                val angleRad = (i * 7.5) * (PI / 180.0)
                                val major = i % 4 == 0
                                val startR = if (major) innerTickR - 2.5.dp.toPx() else innerTickR
                                drawLine(
                                    color = tickColor,
                                    start = Offset(
                                        x = center.x + (startR * cos(angleRad)).toFloat(),
                                        y = center.y + (startR * sin(angleRad)).toFloat()
                                    ),
                                    end = Offset(
                                        x = center.x + (outerR * cos(angleRad)).toFloat(),
                                        y = center.y + (outerR * sin(angleRad)).toFloat()
                                    ),
                                    strokeWidth = if (major) 1.5.dp.toPx() else 1.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
                            .background(AmoledBlack)
                            .border(width = 3.dp, color = ringBorderColor, shape = CircleShape)
                            .padding(7.dp)
                            .clip(CircleShape)
                            .clickable(
                                enabled = !isFinalizing,
                                role = Role.Button,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true, color = RecordCrimson),
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    when {
                                        isCountdown -> onCancelCountdownClick()
                                        isRecording -> onStopClick()
                                        else -> onStartClick()
                                    }
                                }
                            )
                            .semantics { contentDescription = shutterDesc }
                            .testTag("primary_record_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isCountdown) {
                            Box(
                                modifier = Modifier
                                    .size(66.dp)
                                    .clip(CircleShape)
                                    .background(SurfaceBright),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(innerSize)
                                    .clip(RoundedCornerShape(innerCorner))
                                    .background(RecordCrimson)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = isRecording) {
                    Spacer(modifier = Modifier.size(58.dp))
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = when {
                    isCountdown -> "Tap to cancel"
                    isFinalizing -> if (isAudioMode) "Finalizing M4A…" else "Finalizing MP4…"
                    isRecording -> "Tap square to stop & save"
                    isAudioMode -> "Tap to record internal audio"
                    else -> "Tap to record"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
