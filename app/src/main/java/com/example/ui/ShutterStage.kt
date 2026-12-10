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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.example.model.CaptureMode
import com.example.model.FramePacingMode
import com.example.model.HardwareProfile
import com.example.model.RecordingSettings
import com.example.model.RecordingState
import com.example.model.ResolvedEncoderConfig
import com.example.ui.theme.OpticRecThemeTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Only composed while actively recording so idle screens consume 0% GPU animation frames.
 */
@Composable
private fun ActiveRecordingAura(modifier: Modifier = Modifier) {
    val palette = OpticRecThemeTokens.palette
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
    Box(
        modifier = modifier.drawBehind {
            val radius = size.minDimension * 0.66f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.recordCrimson.copy(alpha = pulseAlpha), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.58f),
                    radius = radius
                ),
                center = Offset(size.width * 0.5f, size.height * 0.58f),
                radius = radius
            )
        }
    )
}

@Composable
internal fun AmoledShutterStage(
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
    val palette = OpticRecThemeTokens.palette
    val haptic = LocalHapticFeedback.current
    val isRecording = recordingState is RecordingState.Recording
    val isPaused = (recordingState as? RecordingState.Recording)?.isPaused == true
    val isCountdown = recordingState is RecordingState.Countdown
    val isFinalizing = recordingState is RecordingState.Finalizing
    val isAudioMode = (recordingState as? RecordingState.Recording)?.isAudioOnly
        ?: (settings.captureMode == CaptureMode.AUDIO_ONLY)

    val innerSize by animateDpAsState(
        targetValue = if (isRecording) 30.dp else 60.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "shutter_inner_size"
    )

    val innerCorner by animateDpAsState(
        targetValue = if (isRecording) 9.dp else 30.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "shutter_inner_corner"
    )

    val ringBorderColor by animateColorAsState(
        targetValue = when {
            isPaused -> palette.studioAmber
            isRecording -> palette.recordCrimson
            isCountdown -> palette.opticalCyan
            else -> palette.opticalWhite
        },
        label = "ring_border"
    )

    val countdownFraction by animateFloatAsState(
        targetValue = if (recordingState is RecordingState.Countdown && recordingState.totalSeconds > 0) {
            recordingState.secondsRemaining.toFloat() / recordingState.totalSeconds.toFloat()
        } else 0f,
        animationSpec = tween(durationMillis = 320),
        label = "countdown_arc"
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        if (isRecording && !isPaused) {
            ActiveRecordingAura(modifier = Modifier.matchParentSize())
        }

        // Precision Optical Viewfinder Corners + Subtle Optical Vignette
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val cornerLen = 14.dp.toPx()
                    val inset = 6.dp.toPx()
                    val strokeW = 1.25.dp.toPx()
                    val reticleColor = when {
                        isRecording && !isPaused -> palette.recordCrimson.copy(alpha = 0.55f)
                        isPaused -> palette.studioAmber.copy(alpha = 0.5f)
                        else -> palette.outlineHighlight.copy(alpha = 0.65f)
                    }
                    // Top-Left
                    drawLine(reticleColor, Offset(inset, inset), Offset(inset + cornerLen, inset), strokeW)
                    drawLine(reticleColor, Offset(inset, inset), Offset(inset, inset + cornerLen), strokeW)
                    // Top-Right
                    drawLine(reticleColor, Offset(size.width - inset, inset), Offset(size.width - inset - cornerLen, inset), strokeW)
                    drawLine(reticleColor, Offset(size.width - inset, inset), Offset(size.width - inset, inset + cornerLen), strokeW)
                    // Bottom-Left
                    drawLine(reticleColor, Offset(inset, size.height - inset), Offset(inset + cornerLen, size.height - inset), strokeW)
                    drawLine(reticleColor, Offset(inset, size.height - inset), Offset(inset, size.height - inset - cornerLen), strokeW)
                    // Bottom-Right
                    drawLine(reticleColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset - cornerLen, size.height - inset), strokeW)
                    drawLine(reticleColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset, size.height - inset - cornerLen), strokeW)

                    if (!isRecording || isPaused) {
                        val radius = size.minDimension * 0.64f
                        val tint = if (isPaused) palette.studioAmber else palette.opticalWhite
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(tint.copy(alpha = 0.05f), Color.Transparent),
                                center = Offset(size.width * 0.5f, size.height * 0.58f),
                                radius = radius
                            ),
                            center = Offset(size.width * 0.5f, size.height * 0.58f),
                            radius = radius
                        )
                    }
                }
                .padding(vertical = 12.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            StatusPill(
                isCountdown = isCountdown,
                isFinalizing = isFinalizing,
                isPaused = isPaused,
                isRecording = isRecording,
                isAudioMode = isAudioMode
            )

            Spacer(modifier = Modifier.height(10.dp))

            when (recordingState) {
                is RecordingState.Recording -> LiveRecordingReadout(recordingState)
                is RecordingState.Countdown -> CountdownReadout(
                    state = recordingState,
                    isAudioMode = isAudioMode,
                    settings = settings,
                    resolvedConfig = resolvedConfig
                )
                is RecordingState.Finalizing -> FinalizingReadout(isAudioMode)
                else -> StandbyReadout(
                    isAudioMode = isAudioMode,
                    settings = settings,
                    hardwareProfile = hardwareProfile,
                    resolvedConfig = resolvedConfig,
                    onOpenHardwareSheet = onOpenHardwareSheet
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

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
                        color = palette.surfaceElevated,
                        border = BorderStroke(1.dp, palette.outlineHighlight),
                        modifier = Modifier
                            .size(54.dp)
                            .testTag("pause_resume_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = stringResource(
                                    if (isPaused) R.string.action_resume else R.string.action_pause
                                ),
                                tint = if (isPaused) palette.studioAmber else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(26.dp)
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
                            val innerTickR = outerR - 4.5.dp.toPx()
                            val tickColor = when {
                                isRecording -> palette.recordCrimson.copy(alpha = 0.65f)
                                isCountdown -> palette.opticalCyan.copy(alpha = 0.55f)
                                else -> palette.outlineHighlight.copy(alpha = 0.85f)
                            }
                            for (i in 0 until 60) {
                                val angleRad = (i * 6.0) * (PI / 180.0)
                                val major = i % 5 == 0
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
                                    strokeWidth = if (major) 1.5.dp.toPx() else 0.9.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                            if (isCountdown && countdownFraction > 0f) {
                                val arcRadius = outerR - 9.dp.toPx()
                                drawArc(
                                    color = palette.opticalCyan,
                                    startAngle = -90f,
                                    sweepAngle = 360f * countdownFraction,
                                    useCenter = false,
                                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                                    size = Size(arcRadius * 2f, arcRadius * 2f),
                                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(86.dp)
                            .clip(CircleShape)
                            .background(palette.amoledBlack)
                            .border(width = 3.dp, color = ringBorderColor, shape = CircleShape)
                            .padding(6.dp)
                            .clip(CircleShape)
                            .clickable(
                                enabled = !isFinalizing,
                                role = Role.Button,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true, color = palette.recordCrimson),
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
                                    .size(60.dp)
                                    .clip(CircleShape)
                                    .background(palette.surfaceBright),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(innerSize)
                                    .clip(RoundedCornerShape(innerCorner))
                                    .background(palette.recordCrimson)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = isRecording) {
                    Spacer(modifier = Modifier.size(54.dp))
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = when {
                    isCountdown -> "Tap to cancel"
                    isFinalizing -> if (isAudioMode) "Finalizing studio audio…" else "Finalizing MP4 container…"
                    isRecording -> "Tap square to stop & save"
                    isAudioMode -> "Tap to record ${settings.effectiveAudioQuality.shortLabel} audio"
                    else -> "Tap to start capture"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusPill(
    isCountdown: Boolean,
    isFinalizing: Boolean,
    isPaused: Boolean,
    isRecording: Boolean,
    isAudioMode: Boolean
) {
    val palette = OpticRecThemeTokens.palette
    val statusText = when {
        isCountdown -> stringResource(R.string.status_countdown)
        isFinalizing -> stringResource(if (isAudioMode) R.string.status_finalizing_audio else R.string.status_finalizing)
        isPaused -> stringResource(R.string.status_paused)
        isRecording -> stringResource(R.string.status_recording)
        else -> stringResource(R.string.status_ready)
    }
    val statusBg = when {
        isPaused -> palette.studioAmberContainer
        isRecording -> palette.recordCrimsonContainer
        isCountdown -> palette.opticalCyanContainer
        else -> palette.surfaceCard
    }
    val statusFg = when {
        isPaused -> palette.studioAmber
        isRecording -> palette.recordCrimson
        isCountdown -> palette.opticalCyan
        else -> MaterialTheme.colorScheme.onSurface
    }
    val dotColor = when {
        isPaused -> palette.studioAmber
        isRecording -> palette.recordCrimson
        isCountdown -> palette.opticalCyan
        else -> palette.studioEmerald
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = statusBg,
        border = BorderStroke(1.dp, if (isRecording || isPaused || isCountdown) statusFg.copy(alpha = 0.4f) else palette.outlineHairline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = statusFg
            )
        }
    }
}

@Composable
private fun LiveRecordingReadout(state: RecordingState.Recording) {
    val palette = OpticRecThemeTokens.palette
    Text(
        text = Formatters.formatLiveTimecode(state.elapsedMs),
        style = MaterialTheme.typography.displayLarge,
        color = MaterialTheme.colorScheme.onSurface
    )
    Spacer(modifier = Modifier.height(6.dp))
    val telemetry = if (state.isAudioOnly) {
        "${state.activeCodecLabel} · ${state.activeAudioLabel} · ${Formatters.formatFileSize(state.estimatedBytes)}"
    } else {
        val shownFps = if (state.measuredFps > 0) state.measuredFps else state.activeFps
        val mbpsPart = if (state.liveBitrateKbps > 0) {
            String.format(java.util.Locale.US, " · %.1f Mb/s", state.liveBitrateKbps / 1000.0)
        } else ""
        "${state.activeWidth}×${state.activeHeight} · $shownFps FPS$mbpsPart · ${Formatters.formatFileSize(state.estimatedBytes)}"
    }
    val color = when {
        state.isAudioOnly -> palette.studioEmerald
        (if (state.measuredFps > 0) state.measuredFps else state.activeFps) >= 55 -> palette.studioEmerald
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = palette.surfaceCard,
        border = BorderStroke(1.dp, palette.outlineHairline)
    ) {
        Text(
            text = telemetry,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        )
    }
    if (state.isAudioOnly || state.activeAudioLabel != AudioSourceOption.MUTE.shortLabel) {
        Spacer(modifier = Modifier.height(10.dp))
        StereoBallisticVuMeter(
            levelLeft = state.audioLevelLeft,
            levelRight = state.audioLevelRight,
            isPaused = state.isPaused
        )
    }
}

@Composable
private fun CountdownReadout(
    state: RecordingState.Countdown,
    isAudioMode: Boolean,
    settings: RecordingSettings,
    resolvedConfig: ResolvedEncoderConfig
) {
    val palette = OpticRecThemeTokens.palette
    Text(
        text = state.secondsRemaining.toString(),
        style = MaterialTheme.typography.displayLarge,
        color = palette.opticalWhite
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = if (isAudioMode) {
            "${settings.effectiveAudioQuality.label} · ${settings.effectiveAudioSource.shortLabel} · 48 kHz"
        } else {
            "${resolvedConfig.width}×${resolvedConfig.height} · ${resolvedConfig.fps} FPS · ${resolvedConfig.codecDisplayLabel}"
        },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun FinalizingReadout(isAudioMode: Boolean) {
    val palette = OpticRecThemeTokens.palette
    CircularProgressIndicator(
        modifier = Modifier
            .padding(vertical = 8.dp)
            .size(34.dp),
        color = palette.opticalWhite,
        strokeWidth = 3.dp
    )
    Text(
        text = if (isAudioMode) "Saving to Music/OpticRec…" else "Saving to Movies/OpticRec…",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun StandbyReadout(
    isAudioMode: Boolean,
    settings: RecordingSettings,
    hardwareProfile: HardwareProfile,
    resolvedConfig: ResolvedEncoderConfig,
    onOpenHardwareSheet: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    if (isAudioMode) {
        val q = settings.effectiveAudioQuality
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (q.isLosslessWav) "WAV Lossless" else "M4A Stereo",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (q.isLosslessWav) palette.opticalCyanContainer else palette.studioEmeraldContainer,
                border = BorderStroke(
                    1.dp,
                    (if (q.isLosslessWav) palette.opticalCyan else palette.studioEmerald).copy(alpha = 0.45f)
                )
            ) {
                Text(
                    text = if (q.isLosslessWav) "1536 kbps" else q.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (q.isLosslessWav) palette.opticalCyan else palette.studioEmerald,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = palette.surfaceCard,
            border = BorderStroke(1.dp, palette.outlineHairline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(palette.studioEmerald)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${settings.effectiveAudioSource.label} · 48 kHz · Soft Limiter",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        val isExactNative =
            (resolvedConfig.width == hardwareProfile.nativeWidth && resolvedConfig.height == hardwareProfile.nativeHeight) ||
            (resolvedConfig.width == hardwareProfile.nativeHeight && resolvedConfig.height == hardwareProfile.nativeWidth)
        val displayHz = max(hardwareProfile.currentRefreshRateHz, hardwareProfile.maxRefreshRateHz)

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
                color = if (isExactNative) palette.studioEmeraldContainer else palette.surfaceElevated,
                border = BorderStroke(
                    1.dp,
                    if (isExactNative) palette.studioEmerald.copy(alpha = 0.45f) else palette.outlineHairline
                )
            ) {
                Text(
                    text = if (isExactNative) "1:1 · ${displayHz}Hz" else "${displayHz}Hz",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isExactNative) palette.studioEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(7.dp))

        Surface(
            onClick = onOpenHardwareSheet,
            shape = RoundedCornerShape(50),
            color = palette.surfaceCard,
            border = BorderStroke(1.dp, palette.outlineHairline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (resolvedConfig.isHardwareAccelerated) palette.studioEmerald else palette.studioAmber)
                )
                Spacer(modifier = Modifier.width(6.dp))
                val paceTag = if (settings.framePacingMode == FramePacingMode.CFR_SYNC_LOCK) "CFR" else "Direct"
                Text(
                    text = "${resolvedConfig.fps} FPS · ${Formatters.formatBitrateMbps(resolvedConfig.bitrateBps)} · $paceTag · ${settings.audioSource.shortLabel}",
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
                color = palette.studioAmber.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
