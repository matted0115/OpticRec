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
import com.example.model.HardwareProfile
import com.example.model.ResolvedEncoderConfig
import com.example.ui.theme.AmoledBlack
import com.example.ui.theme.OpticalWhite
import com.example.ui.theme.OutlineHairline
import com.example.ui.theme.OutlineSubtle
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.theme.SurfaceCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HardwareSpecsSheet(
    profile: HardwareProfile,
    resolved: ResolvedEncoderConfig,
    onOpenBatterySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    border = BorderStroke(1.dp, StudioEmerald.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = StudioEmerald,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (resolved.isHardwareAccelerated) "HW GPU" else "ACTIVE",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioEmerald
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(24.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, OutlineHairline)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SpecRow(
                        icon = Icons.Rounded.Smartphone,
                        label = "Phone Display",
                        value = "${profile.nativeWidth} × ${profile.nativeHeight}",
                        detail = "${profile.densityDpi} DPI · Active ${profile.currentRefreshRateHz} Hz (Max ${profile.maxRefreshRateHz} Hz)"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = OutlineSubtle)
                    val isExactNative =
                        (resolved.width == profile.nativeWidth && resolved.height == profile.nativeHeight) ||
                        (resolved.width == profile.nativeHeight && resolved.height == profile.nativeWidth)
                    SpecRow(
                        icon = Icons.Rounded.DeveloperBoard,
                        label = "Capture Output",
                        value = "${resolved.width} × ${resolved.height}",
                        detail = when {
                            isExactNative && resolved.rotationDegrees == 90 ->
                                "1:1 Original Native via Event-Driven 90° HW (${resolved.encoderWidth}×${resolved.encoderHeight}) · BT.709"
                            isExactNative ->
                                "1:1 Original Native · Direct Zero-Copy Surface · BT.709"
                            resolved.isDownscaledByHardwareLimit ->
                                "Hardware VPU ceiling is ${resolved.maxSupportedWidth}×${resolved.maxSupportedHeight}; exact aspect ratio preserved"
                            else ->
                                "Scaled Output · Direct Zero-Copy Surface · BT.709"
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = OutlineSubtle)
                    SpecRow(
                        icon = Icons.Rounded.HighQuality,
                        label = "Active Video Encoder",
                        value = resolved.codecDisplayLabel,
                        detail = resolved.codecName.ifBlank { resolved.mimeType }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = OutlineSubtle)
                    SpecRow(
                        icon = Icons.Rounded.Speed,
                        label = "Frame Rate & Bitrate",
                        value = "${resolved.fps} FPS · ${Formatters.formatBitrateMbps(resolved.bitrateBps)}",
                        detail = "${if (resolved.isDirectZeroCopy) "Direct Surface (0% GPU)" else "Event-Driven 90° GPU"} · ${if (resolved.supportsVbr) "VBR Master" else "CBR"}"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = OutlineSubtle)
                    SpecRow(
                        icon = Icons.Rounded.Memory,
                        label = "Architecture & OS",
                        value = if (profile.isArm64V8a) "ARM64-V8A" else profile.cpuAbi.uppercase(),
                        detail = profile.androidVersionLabel,
                        valueColor = if (profile.isArm64V8a) StudioEmerald else MaterialTheme.colorScheme.onSurface
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = OutlineSubtle)
                    SpecRow(
                        icon = Icons.Rounded.GraphicEq,
                        label = "Audio Engine",
                        value = "AAC-LC 48 kHz · 320 kbps",
                        detail = if (profile.supportsInternalAudio) {
                            "Stereo Internal AudioPlaybackCapture + Dual-Thread Mic Mixer"
                        } else {
                            "Requires Android 10+ for internal audio"
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = OutlineSubtle)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SpecRow(
                            icon = Icons.Rounded.BatteryChargingFull,
                            label = "Battery Protection",
                            value = if (profile.isBatteryUnrestricted) "Unrestricted" else "Restricted",
                            detail = if (profile.isBatteryUnrestricted) {
                                "Background capture exempt from battery sleep"
                            } else {
                                "Set Battery to Unrestricted in App Info for long recordings"
                            },
                            valueColor = if (profile.isBatteryUnrestricted) StudioEmerald else StudioAmber,
                            modifier = Modifier.weight(1f)
                        )
                        if (!profile.isBatteryUnrestricted) {
                            TextButton(onClick = onOpenBatterySettings) {
                                Text(text = "Fix", color = OpticalWhite)
                            }
                        }
                    }
                    if (profile.freeStorageBytes > 0L) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = OutlineSubtle)
                        SpecRow(
                            icon = Icons.Rounded.Storage,
                            label = "Available Storage",
                            value = Formatters.formatFileSize(profile.freeStorageBytes),
                            detail = "Auto-saves directly to Movies/OpticRec"
                        )
                    }
                }
            }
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
