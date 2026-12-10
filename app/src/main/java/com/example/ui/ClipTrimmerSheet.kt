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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.RecordedVideo
import com.example.ui.theme.OpticRecThemeTokens

/**
 * Hardware-speed, zero-re-encoding Lossless MP4 Trimmer sheet.
 * Copies original encoded packets directly via MediaExtractor -> MediaMuxer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipTrimmerSheet(
    video: RecordedVideo,
    isProcessing: Boolean,
    onConfirmTrim: (startMs: Long, endMs: Long) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val totalMs = video.durationMs.coerceAtLeast(1_000L)
    val totalFloat = totalMs.toFloat()

    var range by remember(video.uri, totalMs) { mutableStateOf(0f..totalFloat) }
    val startMs = range.start.toLong().coerceIn(0L, totalMs)
    val endMs = range.endInclusive.toLong().coerceIn(startMs, totalMs)
    val clipDurationMs = (endMs - startMs).coerceAtLeast(0L)
    val canTrim = !isProcessing && clipDurationMs >= 300L

    ModalBottomSheet(
        onDismissRequest = { if (!isProcessing) onDismiss() },
        sheetState = sheetState,
        containerColor = palette.amoledBlack,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column {
                Text(
                    text = stringResource(R.string.trim_sheet_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.trim_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, palette.outlineHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = video.displayName.removeSuffix(".mp4").removeSuffix(".MP4"),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TrimTimeBadge(
                            label = "IN",
                            value = Formatters.formatDuration(startMs),
                            accentColor = palette.opticalWhite,
                            modifier = Modifier.weight(1f)
                        )
                        TrimTimeBadge(
                            label = "CLIP",
                            value = Formatters.formatDuration(clipDurationMs),
                            accentColor = palette.opticalCyan,
                            modifier = Modifier.weight(1f)
                        )
                        TrimTimeBadge(
                            label = "OUT",
                            value = Formatters.formatDuration(endMs),
                            accentColor = palette.opticalWhite,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    RangeSlider(
                        value = range,
                        onValueChange = { next ->
                            val minSpan = minOf(300f, totalFloat)
                            if (next.endInclusive - next.start >= minSpan) {
                                range = next
                            }
                        },
                        valueRange = 0f..totalFloat,
                        enabled = !isProcessing,
                        modifier = Modifier.testTag("trim_range_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = palette.opticalWhite,
                            activeTrackColor = palette.opticalCyan,
                            inactiveTrackColor = palette.outlineHairline
                        )
                    )

                    Text(
                        text = "Original file stays untouched · Keyframe-aligned stream copy",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = { onConfirmTrim(startMs, endMs) },
                enabled = canTrim,
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.opticalWhite,
                    contentColor = palette.onOpticalWhite
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("confirm_trim_button")
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = palette.onOpticalWhite,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(text = "Trimming stream…", style = MaterialTheme.typography.labelLarge)
                } else {
                    Icon(
                        imageVector = Icons.Rounded.ContentCut,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.trim_save_cta),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun TrimTimeBadge(
    label: String,
    value: String,
    accentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surfacePitch,
        border = BorderStroke(1.dp, palette.outlineSubtle),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = accentColor
            )
        }
    }
}
