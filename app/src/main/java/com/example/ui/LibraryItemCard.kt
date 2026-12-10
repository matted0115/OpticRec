package com.example.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.RecordedVideo
import com.example.ui.theme.OpticRecThemeTokens

internal fun stripMediaExtension(name: String): String {
    return name
        .removeSuffix(".mp4").removeSuffix(".MP4")
        .removeSuffix(".m4a").removeSuffix(".M4A")
        .removeSuffix(".wav").removeSuffix(".WAV")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RecordingItemCard(
    video: RecordedVideo,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    isProcessingClip: Boolean,
    loadThumbnail: suspend (Uri) -> Bitmap?,
    loadAudioWaveform: suspend (RecordedVideo, Int) -> List<Float>,
    onPlay: () -> Unit,
    onToggleSelect: () -> Unit,
    onLongPress: () -> Unit,
    onShare: () -> Unit,
    onTrim: () -> Unit,
    onExtractAudio: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    var thumbnail by remember(video.uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(video.uri, video.isAudioOnly) {
        if (!video.isAudioOnly) {
            thumbnail = loadThumbnail(video.uri)
        }
    }

    val cardBorder = if (isSelected) palette.opticalCyan else palette.outlineHairline

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = palette.surfaceCard,
        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("recording_card_${video.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (video.isAudioOnly) {
                AudioClipPreviewBanner(
                    video = video,
                    isSelectionMode = isSelectionMode,
                    isSelected = isSelected,
                    loadAudioWaveform = loadAudioWaveform,
                    onClick = if (isSelectionMode) onToggleSelect else onPlay,
                    onLongClick = onLongPress
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .background(palette.surfaceElevated)
                        .combinedClickable(
                            onClick = if (isSelectionMode) onToggleSelect else onPlay,
                            onLongClick = onLongPress
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = thumbnail
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = video.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(40.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                                )
                            )
                    )

                    if (isSelectionMode) {
                        Surface(
                            shape = CircleShape,
                            color = palette.amoledBlack.copy(alpha = 0.78f),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                                .size(32.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                    contentDescription = if (isSelected) "Selected" else "Not selected",
                                    tint = if (isSelected) palette.opticalCyan else palette.opticalWhite,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    } else {
                        Surface(
                            shape = CircleShape,
                            color = palette.amoledBlack.copy(alpha = 0.80f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                            modifier = Modifier.size(54.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = stringResource(R.string.action_play),
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }
                    }

                    if (video.codecLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = palette.amoledBlack.copy(alpha = 0.84f),
                            border = BorderStroke(1.dp, palette.outlineHairline),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                        ) {
                            Text(
                                text = video.codecLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (video.codecLabel == "AV1") palette.opticalCyan else palette.opticalWhite,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.amoledBlack.copy(alpha = 0.86f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = Formatters.formatDuration(video.durationMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    if (video.width > 0 && video.height > 0) {
                        val specBadge = buildString {
                            append("${video.width}×${video.height}")
                            if (video.fps > 0) append(" · ${video.fps} FPS")
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.amoledBlack.copy(alpha = 0.86f),
                            border = BorderStroke(1.dp, palette.outlineHairline),
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(12.dp)
                        ) {
                            Text(
                                text = specBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (video.fps >= 55) palette.studioEmerald else palette.opticalWhite,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stripMediaExtension(video.displayName),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val bitrateSuffix = if (video.bitrateBps >= 500_000 && !video.isAudioOnly) {
                            " · ${Formatters.formatBitrateMbps(video.bitrateBps)}"
                        } else ""
                        Text(
                            text = "${Formatters.formatFileSize(video.sizeBytes)}$bitrateSuffix · ${Formatters.formatDate(video.dateAddedSec)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (!isSelectionMode) {
                        if (!video.isAudioOnly) {
                            IconButton(
                                onClick = onTrim,
                                enabled = !isProcessingClip && video.durationMs >= 1000L,
                                modifier = Modifier.testTag("trim_recording_${video.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCut,
                                    contentDescription = stringResource(R.string.action_trim),
                                    tint = palette.opticalCyan
                                )
                            }
                            IconButton(
                                onClick = onExtractAudio,
                                enabled = !isProcessingClip,
                                modifier = Modifier.testTag("extract_audio_${video.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AudioFile,
                                    contentDescription = stringResource(R.string.action_extract_audio),
                                    tint = palette.studioEmerald
                                )
                            }
                        }
                        IconButton(
                            onClick = onShare,
                            modifier = Modifier.testTag("share_recording_${video.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = stringResource(R.string.action_share),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onRename,
                            modifier = Modifier.testTag("rename_recording_${video.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = stringResource(R.string.action_rename),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.testTag("delete_recording_${video.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = palette.recordCrimson.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AudioClipPreviewBanner(
    video: RecordedVideo,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    loadAudioWaveform: suspend (RecordedVideo, Int) -> List<Float>,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    var waveform by remember(video.uri) { mutableStateOf<List<Float>?>(null) }

    LaunchedEffect(video.uri) {
        waveform = loadAudioWaveform(video, 36)
    }

    val isWav = video.isLosslessWav
    val badgeAccent = if (isWav) palette.opticalCyan else palette.studioEmerald
    val badgeBg = if (isWav) palette.opticalCyanContainer else palette.studioEmeraldContainer
    val badgeLabel = if (isWav) "WAV · 48kHz Lossless" else "M4A · Studio Stereo"

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(palette.surfacePitch, palette.surfaceElevated.copy(alpha = 0.72f), palette.surfacePitch)
                )
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = if (isSelectionMode) palette.surfaceCard else palette.opticalWhite,
                border = if (isSelectionMode) BorderStroke(1.dp, badgeAccent) else null,
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when {
                            isSelectionMode && isSelected -> Icons.Rounded.CheckCircle
                            isSelectionMode -> Icons.Rounded.RadioButtonUnchecked
                            else -> Icons.Rounded.PlayArrow
                        },
                        contentDescription = stringResource(R.string.action_play),
                        tint = if (isSelectionMode) (if (isSelected) palette.opticalCyan else palette.opticalWhite) else palette.onOpticalWhite,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeBg,
                        border = BorderStroke(1.dp, badgeAccent.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = badgeAccent,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeAccent
                            )
                        }
                    }

                    Text(
                        text = Formatters.formatDuration(video.durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.opticalWhite
                    )
                }

                // Real hardware-decoded audio waveform peaks
                val peaks = waveform
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                ) {
                    val barCount = peaks?.size ?: 36
                    val gap = 3.dp.toPx()
                    val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
                    for (i in 0 until barCount) {
                        val amp = peaks?.getOrNull(i) ?: 0.18f
                        val barH = (size.height * amp).coerceAtLeast(3.dp.toPx())
                        val topY = (size.height - barH) * 0.5f
                        drawRoundRect(
                            color = if (peaks != null && amp > 0.55f) badgeAccent.copy(alpha = 0.85f) else palette.outlineHighlight,
                            topLeft = Offset(x = i * (barW + gap), y = topY),
                            size = Size(width = barW, height = barH),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                        )
                    }
                }
            }
        }
    }
}
