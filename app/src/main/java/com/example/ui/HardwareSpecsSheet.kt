package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.model.FramePacingMode
import com.example.model.HardwareProfile
import com.example.model.RecordingSettings
import com.example.model.ResolvedEncoderConfig
import com.example.ui.theme.OpticRecThemeTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HardwareSpecsSheet(
    profile: HardwareProfile,
    resolved: ResolvedEncoderConfig,
    settings: RecordingSettings,
    onOpenBatterySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.hw_sheet_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) · ${profile.deviceModel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = palette.studioEmeraldContainer,
                    border = BorderStroke(1.dp, palette.studioEmerald.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = palette.studioEmerald,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (resolved.isHardwareAccelerated) "HW VPU" else "ACTIVE",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.studioEmerald
                        )
                    }
                }
            }

            // Hardware Codec Capability Strip (AV1 / H.265 / H.264)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CodecCapabilityPill(
                    name = "H.264 HW",
                    supported = profile.supportsAvcHw,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityPill(
                    name = "H.265 HW",
                    supported = profile.supportsHevcHw,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityPill(
                    name = "AV1 HW",
                    supported = profile.supportsAv1Hw,
                    highlightCyan = true,
                    modifier = Modifier.weight(1f)
                )
            }

            Surface(
                shape = RoundedCornerShape(24.dp),
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, palette.outlineHairline)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SpecRow(
                        icon = Icons.Rounded.Smartphone,
                        label = "Display Panel",
                        value = "${profile.nativeWidth} × ${profile.nativeHeight}",
                        detail = "${profile.densityDpi} DPI${if (profile.is480DpiClass) " (480 DPI Class)" else ""} · ${profile.currentRefreshRateHz} Hz (Max ${profile.maxRefreshRateHz} Hz)"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = palette.outlineSubtle)

                    val isExactNative =
                        (resolved.width == profile.nativeWidth && resolved.height == profile.nativeHeight) ||
                            (resolved.width == profile.nativeHeight && resolved.height == profile.nativeWidth)
                    val pipelineDesc = when {
                        settings.framePacingMode == FramePacingMode.CFR_SYNC_LOCK && settings.gpuSharpnessBoost ->
                            "GLES 3.0 CFR Sync Lock + 5-Tap Text Clarity · BT.709"
                        settings.framePacingMode == FramePacingMode.CFR_SYNC_LOCK ->
                            "GLES 3.0 Constant-Frame-Rate Sync Lock · BT.709"
                        settings.gpuSharpnessBoost ->
                            "GLES 3.0 5-Tap Text Clarity Shader · BT.709"
                        resolved.rotationDegrees == 90 ->
                            "1:1 Native via Event-Driven 90° GLES 3.0 (${resolved.encoderWidth}×${resolved.encoderHeight}) · BT.709"
                        isExactNative ->
                            "1:1 Original Native · Direct Zero-Copy Surface · BT.709"
                        else ->
                            "Aspect-Locked Output · Direct Zero-Copy Surface · BT.709"
                    }

                    SpecRow(
                        icon = Icons.Rounded.DeveloperBoard,
                        label = "Capture Pipeline",
                        value = "${resolved.width} × ${resolved.height}",
                        detail = pipelineDesc
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = palette.outlineSubtle)

                    SpecRow(
                        icon = Icons.Rounded.HighQuality,
                        label = "Active Video Encoder",
                        value = resolved.codecDisplayLabel,
                        detail = resolved.codecName.ifBlank { resolved.mimeType }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = palette.outlineSubtle)

                    SpecRow(
                        icon = Icons.Rounded.Speed,
                        label = "Frame Rate & Bitrate",
                        value = "${resolved.fps} FPS · ${Formatters.formatBitrateMbps(resolved.bitrateBps)}",
                        detail = "${settings.framePacingMode.label} · ${if (resolved.supportsVbr) "VBR Master" else "CBR"}"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = palette.outlineSubtle)

                    SpecRow(
                        icon = Icons.Rounded.Memory,
                        label = "Target Architecture",
                        value = "ARM64-V8A · API 35+",
                        detail = "${profile.androidVersionLabel} · ${profile.cpuAbi}",
                        valueColor = if (profile.isArm64V8a) palette.studioEmerald else MaterialTheme.colorScheme.onSurface
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = palette.outlineSubtle)

                    SpecRow(
                        icon = Icons.Rounded.GraphicEq,
                        label = "Studio Audio Engine",
                        value = "${settings.effectiveAudioQuality.label} · 48 kHz",
                        detail = "Non-Blocking AudioPlaybackCapture · Mono-Safe Mic Mixer · Tanh Soft Limiter"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = palette.outlineSubtle)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SpecRow(
                            icon = Icons.Rounded.BatteryChargingFull,
                            label = "Battery Protection",
                            value = if (profile.isBatteryUnrestricted) "Unrestricted" else "Restricted",
                            detail = if (profile.isBatteryUnrestricted) {
                                "Foreground capture exempt from background sleep"
                            } else {
                                "Set Battery to Unrestricted in App Info for long sessions"
                            },
                            valueColor = if (profile.isBatteryUnrestricted) palette.studioEmerald else palette.studioAmber,
                            modifier = Modifier.weight(1f)
                        )
                        if (!profile.isBatteryUnrestricted) {
                            TextButton(onClick = onOpenBatterySettings) {
                                Text(text = "Fix", color = palette.opticalWhite)
                            }
                        }
                    }

                    if (profile.freeStorageBytes > 0L) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = palette.outlineSubtle)
                        SpecRow(
                            icon = Icons.Rounded.Storage,
                            label = "Available Storage",
                            value = Formatters.formatFileSize(profile.freeStorageBytes),
                            detail = "Videos -> Movies/OpticRec · Audio -> Music/OpticRec"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CodecCapabilityPill(
    name: String,
    supported: Boolean,
    highlightCyan: Boolean = false,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    val accent = when {
        !supported -> MaterialTheme.colorScheme.onSurfaceVariant
        highlightCyan -> palette.opticalCyan
        else -> palette.studioEmerald
    }
    val bg = when {
        !supported -> palette.surfacePitch
        highlightCyan -> palette.opticalCyanContainer
        else -> palette.studioEmeraldContainer
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, if (supported) accent.copy(alpha = 0.45f) else palette.outlineHairline),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.labelMedium,
                color = accent
            )
            Text(
                text = if (supported) "Ready" else "N/A",
                style = MaterialTheme.typography.labelSmall,
                color = accent.copy(alpha = 0.8f)
            )
        }
    }
}

@Composable
private fun SpecRow(
    icon: ImageVector,
    label: String,
    value: String,
    detail: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
            modifier = Modifier
                .padding(top = 2.dp)
                .size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelMedium,
                    color = valueColor
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            )
        }
    }
}
