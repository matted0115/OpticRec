package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.example.ui.theme.OpticCyan
import com.example.ui.theme.OpticCyanContainer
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun CaptureScreen(
    settings: RecordingSettings,
    hardwareProfile: HardwareProfile,
    resolvedConfig: ResolvedEncoderConfig,
    recordingState: RecordingState,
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
    var showAdvanced by rememberSaveable { mutableStateOf(false) }

    val cardBorderBrush = remember {
        Brush.verticalGradient(listOf(OutlineHighlight.copy(alpha = 0.75f), OutlineHairline))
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
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Minimal Studio Header
            StudioHeaderBar(
                resolvedConfig = resolvedConfig,
                onOpenHardwareSheet = onOpenHardwareSheet
            )

            // Unobtrusive One-Tap Battery Protection Pill (auto-hides once Unrestricted)
            AnimatedVisibility(visible = !hardwareProfile.isBatteryUnrestricted && !isLocked) {
                BatteryProtectionBanner(onClick = onOpenBatterySettings)
            }

            // Centerpiece Sculpted AMOLED Shutter Stage
            ShutterStageCard(
                recordingState = recordingState,
                resolvedConfig = resolvedConfig,
                settings = settings,
                onStartClick = onStartCaptureClick,
                onStopClick = onStopCaptureClick,
                onPauseClick = onPauseClick,
                onResumeClick = onResumeClick,
                onCancelCountdownClick = onCancelCountdownClick
            )

            // Primary 1-Tap Controls Card (FPS, Internal Audio, Full Resolution)
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, cardBorderBrush),
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isLocked) 0.45f else 1f)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    ControlSectionHeader(
                        icon = Icons.Rounded.Speed,
                        title = stringResource(R.string.label_frame_rate),
                        badge = if (settings.fpsOption == FpsOption.AUTO) {
                            "${resolvedConfig.fps} FPS (${hardwareProfile.currentRefreshRateHz} Hz)"
                        } else {
                            "${resolvedConfig.fps} FPS locked"
                        }
                    )
                    SegmentedPillRow(
                        options = FpsOption.entries,
                        selected = settings.fpsOption,
                        enabled = !isLocked,
                        labelProvider = { it.label },
                        tagPrefix = "fps_option",
                        onSelect = onSelectFps
                    )

                    HorizontalDivider(color = OutlineSubtle)

                    ControlSectionHeader(
                        icon = Icons.Rounded.GraphicEq,
                        title = stringResource(R.string.label_audio_source),
                        badge = settings.audioSource.label
                    )
                    AudioSourceGrid(
                        selected = settings.audioSource,
                        enabled = !isLocked,
                        supportsInternalAudio = hardwareProfile.supportsInternalAudio,
                        onSelect = onSelectAudioSource
                    )

                    HorizontalDivider(color = OutlineSubtle)

                    ControlSectionHeader(
                        icon = Icons.Rounded.AspectRatio,
                        title = stringResource(R.string.label_resolution),
                        badge = "${resolvedConfig.width}×${resolvedConfig.height} · ${hardwareProfile.densityDpi} DPI"
                    )
                    SegmentedPillRow(
                        options = ResolutionOption.entries,
                        selected = settings.resolution,
                        enabled = !isLocked,
                        labelProvider = { it.shortLabel },
                        tagPrefix = "res_option",
                        onSelect = onSelectResolution
                    )
                }
            }

            // Clean Expandable Studio Settings Drawer
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, OutlineHairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isLocked) 0.45f else 1f)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .clickable(onClick = { showAdvanced = !showAdvanced })
                            .padding(horizontal = 20.dp, vertical = 14.dp)
                            .testTag("toggle_advanced_options"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = OpticCyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.label_advanced_options),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${resolvedConfig.codecDisplayLabel} · ${Formatters.formatBitrateMbps(resolvedConfig.bitrateBps)} · ${settings.orientation.label} · ${settings.countdown.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Icon(
                            imageVector = if (showAdvanced) {
                                Icons.Rounded.KeyboardArrowUp
                            } else {
                                Icons.Rounded.KeyboardArrowDown
                            },
                            contentDescription = "Expand studio settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(
                        visible = showAdvanced,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .padding(bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            HorizontalDivider(color = OutlineSubtle)

                            ControlSectionHeader(
                                icon = Icons.Rounded.Memory,
                                title = stringResource(R.string.label_encoder),
                                badge = resolvedConfig.codecName.ifBlank { resolvedConfig.codecDisplayLabel }
                            )
                            SegmentedPillRow(
                                options = CodecPreference.entries,
                                selected = settings.codecPreference,
                                enabled = !isLocked,
                                labelProvider = { it.shortLabel },
                                tagPrefix = "codec_option",
                                onSelect = onSelectCodec
                            )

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

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.label_quality),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = Formatters.formatBitrateMbps(resolvedConfig.bitrateBps),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = OpticCyan
                                )
                            }
                            SegmentedPillRow(
                                options = BitrateQuality.entries,
                                selected = settings.bitrateQuality,
                                enabled = !isLocked,
                                labelProvider = { it.label },
                                tagPrefix = "quality_option",
                                onSelect = onSelectQuality
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.label_countdown),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = settings.countdown.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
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
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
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
                                        checkedThumbColor = AmoledBlack,
                                        checkedTrackColor = OpticCyan,
                                        uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        uncheckedTrackColor = SurfaceElevated
                                    )
                                )
                            }

                            // Battery & Storage Status Strip
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    onClick = onOpenBatterySettings,
                                    shape = RoundedCornerShape(14.dp),
                                    color = AmoledBlack,
                                    border = BorderStroke(
                                        1.dp,
                                        if (hardwareProfile.isBatteryUnrestricted) {
                                            StudioEmerald.copy(alpha = 0.35f)
                                        } else {
                                            StudioAmber.copy(alpha = 0.45f)
                                        }
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("battery_status_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.BatteryChargingFull,
                                            contentDescription = null,
                                            tint = if (hardwareProfile.isBatteryUnrestricted) StudioEmerald else StudioAmber,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(
                                                if (hardwareProfile.isBatteryUnrestricted) {
                                                    R.string.battery_status_unrestricted
                                                } else {
                                                    R.string.battery_status_restricted
                                                }
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (hardwareProfile.isBatteryUnrestricted) StudioEmerald else StudioAmber,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (hardwareProfile.freeStorageBytes > 0L) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = AmoledBlack,
                                        border = BorderStroke(1.dp, OutlineSubtle),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Storage,
                                                contentDescription = null,
                                                tint = OpticCyan,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = Formatters.formatFileSize(hardwareProfile.freeStorageBytes),
                                                style = MaterialTheme.typography.labelSmall,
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
            }
        }
    }
}

@Composable
private fun BatteryProtectionBanner(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = StudioAmberContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, StudioAmber.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("battery_protection_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.BatteryChargingFull,
                contentDescription = null,
                tint = StudioAmber,
                modifier = Modifier.size(19.dp)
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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

@Composable
private fun StudioHeaderBar(
    resolvedConfig: ResolvedEncoderConfig,
    onOpenHardwareSheet: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(RecordCrimson)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        Surface(
            onClick = onOpenHardwareSheet,
            shape = RoundedCornerShape(50),
            color = SurfaceCard,
            border = BorderStroke(1.dp, OutlineHighlight),
            modifier = Modifier
                .heightIn(min = 40.dp)
                .testTag("hardware_badge_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (resolvedConfig.isHardwareAccelerated) StudioEmerald else OpticCyan)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = "${resolvedConfig.codecDisplayLabel} · ${resolvedConfig.fps} FPS",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun ShutterStageCard(
    recordingState: RecordingState,
    resolvedConfig: ResolvedEncoderConfig,
    settings: RecordingSettings,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onCancelCountdownClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val isRecording = recordingState is RecordingState.Recording
    val isPaused = (recordingState as? RecordingState.Recording)?.isPaused == true
    val isCountdown = recordingState is RecordingState.Countdown
    val isFinalizing = recordingState is RecordingState.Finalizing

    val pulseTransition = rememberInfiniteTransition(label = "rec_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.14f,
        targetValue = 0.34f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    val glowColor by animateColorAsState(
        targetValue = when {
            isRecording && !isPaused -> RecordCrimson
            isPaused -> StudioAmber
            else -> OpticCyan
        },
        label = "glow_color"
    )

    val innerSize by animateDpAsState(
        targetValue = if (isRecording) 34.dp else 64.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "shutter_inner_size"
    )

    val innerCorner by animateDpAsState(
        targetValue = if (isRecording) 10.dp else 32.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "shutter_inner_corner"
    )

    val ringBorderColor by animateColorAsState(
        targetValue = when {
            isPaused -> StudioAmber
            isRecording -> RecordCrimson
            else -> Color(0xFFE2E8F0)
        },
        label = "ring_border"
    )

    val borderBrush = remember(isRecording, isPaused) {
        when {
            isPaused -> Brush.verticalGradient(listOf(StudioAmber.copy(alpha = 0.55f), OutlineHairline))
            isRecording -> Brush.verticalGradient(listOf(RecordCrimson.copy(alpha = 0.65f), OutlineHairline))
            else -> Brush.verticalGradient(listOf(OutlineHighlight.copy(alpha = 0.85f), OutlineHairline))
        }
    }

    Surface(
        shape = RoundedCornerShape(32.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, borderBrush),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val radius = size.minDimension * 0.78f
                    val alpha = if (isRecording && !isPaused) pulseAlpha else 0.10f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glowColor.copy(alpha = alpha), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.48f),
                            radius = radius
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.48f),
                        radius = radius
                    )
                }
                .padding(horizontal = 22.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val statusText = when {
                isCountdown -> stringResource(R.string.status_countdown)
                isFinalizing -> stringResource(R.string.status_finalizing)
                isPaused -> stringResource(R.string.status_paused)
                isRecording -> stringResource(R.string.status_recording)
                else -> stringResource(R.string.status_ready)
            }
            val statusBg = when {
                isPaused -> StudioAmberContainer
                isRecording -> RecordCrimsonContainer
                else -> OpticCyanContainer
            }
            val statusFg = when {
                isPaused -> StudioAmber
                isRecording -> RecordCrimson
                else -> OpticCyan
            }

            Surface(
                shape = RoundedCornerShape(50),
                color = statusBg,
                border = BorderStroke(1.dp, statusFg.copy(alpha = 0.25f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusFg)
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
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${recordingState.activeWidth}×${recordingState.activeHeight} · ${recordingState.activeFps} FPS · ${recordingState.activeCodecLabel} · ${Formatters.formatFileSize(recordingState.estimatedBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (recordingState.activeAudioLabel != AudioSourceOption.MUTE.shortLabel) {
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
                        color = OpticCyan
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${resolvedConfig.width}×${resolvedConfig.height} · ${resolvedConfig.fps} FPS · ${resolvedConfig.codecDisplayLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is RecordingState.Finalizing -> {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(vertical = 8.dp)
                            .size(36.dp),
                        color = OpticCyan,
                        strokeWidth = 3.dp
                    )
                    Text(
                        text = "Writing MP4 to Movies/OpticRec…",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    Text(
                        text = "${resolvedConfig.width} × ${resolvedConfig.height}",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${resolvedConfig.fps} FPS · ${settings.audioSource.shortLabel} · ${resolvedConfig.codecDisplayLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)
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
                        .size(116.dp)
                        .drawBehind {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val outerR = size.minDimension / 2f - 1.dp.toPx()
                            val innerTickR = outerR - 5.dp.toPx()
                            val tickColor = if (isRecording) {
                                RecordCrimson.copy(alpha = 0.45f)
                            } else {
                                OutlineHighlight.copy(alpha = 0.85f)
                            }
                            for (i in 0 until 36) {
                                val angleRad = (i * 10.0) * (PI / 180.0)
                                val major = i % 3 == 0
                                val startR = if (major) innerTickR - 2.dp.toPx() else innerTickR
                                val start = Offset(
                                    x = center.x + (startR * cos(angleRad)).toFloat(),
                                    y = center.y + (startR * sin(angleRad)).toFloat()
                                )
                                val end = Offset(
                                    x = center.x + (outerR * cos(angleRad)).toFloat(),
                                    y = center.y + (outerR * sin(angleRad)).toFloat()
                                )
                                drawLine(
                                    color = tickColor,
                                    start = start,
                                    end = end,
                                    strokeWidth = if (major) 1.5.dp.toPx() else 1.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(94.dp)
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
                                    .size(64.dp)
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
                    isFinalizing -> "Saving recording…"
                    isRecording -> "Tap square to stop & save"
                    else -> "Tap to start recording"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LiveAudioLevelMeter(
    level: Float,
    isPaused: Boolean
) {
    val smoothLevel by animateFloatAsState(
        targetValue = if (isPaused) 0f else level.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 110),
        label = "audio_level"
    )
    Canvas(
        modifier = Modifier
            .width(156.dp)
            .height(10.dp)
    ) {
        val barCount = 16
        val gap = 3.dp.toPx()
        val barWidth = (size.width - gap * (barCount - 1)) / barCount
        val activeBars = (smoothLevel * barCount).toInt()
        for (i in 0 until barCount) {
            val isLit = i < activeBars
            val barColor = when {
                !isLit -> OutlineHairline
                i >= 13 -> RecordCrimson
                i >= 10 -> StudioAmber
                else -> OpticCyan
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
private fun ControlSectionHeader(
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
                tint = OpticCyan,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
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
private fun <T> SegmentedPillRow(
    options: List<T>,
    selected: T,
    enabled: Boolean,
    labelProvider: (T) -> String,
    tagPrefix: String,
    onSelect: (T) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AmoledBlack,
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
                    targetValue = if (isSelected) OpticCyan else Color.Transparent,
                    label = "seg_bg"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) AmoledBlack else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "seg_fg"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(bgColor)
                        .clickable(
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { onSelect(item) }
                        )
                        .testTag("${tagPrefix}_$index"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = labelProvider(item),
                        style = MaterialTheme.typography.labelLarge,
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
private fun AudioSourceGrid(
    selected: AudioSourceOption,
    enabled: Boolean,
    supportsInternalAudio: Boolean,
    onSelect: (AudioSourceOption) -> Unit
) {
    val items = listOf(
        Triple(AudioSourceOption.INTERNAL, Icons.Rounded.GraphicEq, supportsInternalAudio),
        Triple(AudioSourceOption.INTERNAL_AND_MIC, Icons.Rounded.RecordVoiceOver, supportsInternalAudio),
        Triple(AudioSourceOption.MIC, Icons.Rounded.Mic, true),
        Triple(AudioSourceOption.MUTE, Icons.Rounded.VolumeOff, true)
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items.forEach { (option, icon, supported) ->
            val isSelected = option == selected
            val canClick = enabled && supported
            val containerColor by animateColorAsState(
                targetValue = if (isSelected) OpticCyanContainer else AmoledBlack,
                label = "audio_bg"
            )
            val borderColor by animateColorAsState(
                targetValue = if (isSelected) OpticCyan else OutlineSubtle,
                label = "audio_border"
            )
            val contentColor by animateColorAsState(
                targetValue = if (isSelected) OpticCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                label = "audio_fg"
            )

            Surface(
                onClick = { if (canClick) onSelect(option) },
                enabled = canClick,
                shape = RoundedCornerShape(16.dp),
                color = containerColor,
                border = BorderStroke(1.dp, borderColor),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 66.dp)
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
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
