package com.example.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.RecordedVideo
import com.example.ui.theme.AmoledBlack
import com.example.ui.theme.OnOpticalWhite
import com.example.ui.theme.OpticalWhite
import com.example.ui.theme.OutlineHairline
import com.example.ui.theme.OutlineHighlight
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.StudioEmerald
import com.example.ui.theme.StudioEmeraldContainer
import com.example.ui.theme.SurfaceCard
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfacePitch
import kotlin.math.abs
import kotlin.math.sin

private enum class LibraryFilter {
    ALL, VIDEO, AUDIO
}

@Composable
fun LibraryScreen(
    recordings: List<RecordedVideo>,
    isLoading: Boolean,
    loadThumbnail: suspend (Uri) -> Bitmap?,
    onRefresh: () -> Unit,
    onPlayVideo: (RecordedVideo) -> Unit,
    onShareVideo: (RecordedVideo) -> Unit,
    onRenameVideo: (RecordedVideo, String) -> Unit,
    onDeleteVideo: (RecordedVideo) -> Unit,
    onNavigateToCapture: () -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingDelete by remember { mutableStateOf<RecordedVideo?>(null) }
    var pendingRename by remember { mutableStateOf<RecordedVideo?>(null) }
    var selectedFilter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }

    val hasAudioClips = remember(recordings) { recordings.any { it.isAudioOnly } }
    val hasVideoClips = remember(recordings) { recordings.any { !it.isAudioOnly } }
    val showFilterBar = hasAudioClips && hasVideoClips

    val activeFilter = if (showFilterBar) selectedFilter else LibraryFilter.ALL
    val filteredRecordings = remember(recordings, activeFilter) {
        when (activeFilter) {
            LibraryFilter.ALL -> recordings
            LibraryFilter.VIDEO -> recordings.filter { !it.isAudioOnly }
            LibraryFilter.AUDIO -> recordings.filter { it.isAudioOnly }
        }
    }
    val totalBytes = remember(filteredRecordings) { filteredRecordings.sumOf { it.sizeBytes } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AmoledBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.library_title),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = if (recordings.isEmpty()) {
                            "Movies & Music / OpticRec"
                        } else {
                            "${filteredRecordings.size} clips · ${Formatters.formatFileSize(totalBytes)}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    onClick = onRefresh,
                    shape = CircleShape,
                    color = SurfaceCard,
                    border = BorderStroke(1.dp, OutlineHairline),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("library_refresh_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh recordings",
                            tint = OpticalWhite,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (showFilterBar) {
                SegmentedPillRow(
                    options = LibraryFilter.entries,
                    selected = activeFilter,
                    enabled = true,
                    labelProvider = { filter ->
                        when (filter) {
                            LibraryFilter.ALL -> "All (${recordings.size})"
                            LibraryFilter.VIDEO -> "Video"
                            LibraryFilter.AUDIO -> "Audio"
                        }
                    },
                    tagPrefix = "library_filter",
                    onSelect = { selectedFilter = it }
                )
                Spacer(modifier = Modifier.height(14.dp))
            }

            if (recordings.isEmpty() && !isLoading) {
                EmptyLibraryView(
                    onCaptureClick = onNavigateToCapture,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(filteredRecordings, key = { "${if (it.isAudioOnly) "a" else "v"}_${it.id}" }) { clip ->
                        RecordingItemCard(
                            video = clip,
                            loadThumbnail = loadThumbnail,
                            onPlay = { onPlayVideo(clip) },
                            onShare = { onShareVideo(clip) },
                            onRename = { pendingRename = clip },
                            onDelete = { pendingDelete = clip }
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { clip ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = SurfaceCard,
            title = {
                Text(
                    text = stringResource(R.string.dialog_delete_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(
                        if (clip.isAudioOnly) R.string.dialog_delete_audio_message else R.string.dialog_delete_message
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteVideo(clip)
                        pendingDelete = null
                    },
                    modifier = Modifier.testTag("confirm_delete_button")
                ) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = RecordCrimson
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }

    pendingRename?.let { clip ->
        var draftName by remember(clip.id, clip.isAudioOnly) {
            mutableStateOf(stripMediaExtension(clip.displayName))
        }
        AlertDialog(
            onDismissRequest = { pendingRename = null },
            containerColor = SurfaceCard,
            title = {
                Text(
                    text = stringResource(R.string.dialog_rename_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it },
                    singleLine = true,
                    label = { Text("File name") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_input_field")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameVideo(clip, draftName)
                        pendingRename = null
                    },
                    modifier = Modifier.testTag("confirm_rename_button")
                ) {
                    Text(
                        text = stringResource(R.string.action_save),
                        color = OpticalWhite
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRename = null }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

private fun stripMediaExtension(name: String): String {
    return name
        .removeSuffix(".mp4")
        .removeSuffix(".MP4")
        .removeSuffix(".m4a")
        .removeSuffix(".M4A")
}

@Composable
private fun EmptyLibraryView(
    onCaptureClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = SurfaceCard,
            border = BorderStroke(1.dp, OutlineHairline),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Image(
                    painter = painterResource(id = R.drawable.img_empty_recordings_1795694011819),
                    contentDescription = "No recordings illustration",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, AmoledBlack.copy(alpha = 0.65f))
                            )
                        )
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.library_empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(modifier = Modifier.height(22.dp))
        Button(
            onClick = onCaptureClick,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = OpticalWhite,
                contentColor = OnOpticalWhite
            ),
            modifier = Modifier
                .heightIn(min = 50.dp)
                .testTag("empty_library_capture_cta")
        ) {
            Icon(
                imageVector = Icons.Rounded.FiberManualRecord,
                contentDescription = null,
                tint = RecordCrimson,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.library_start_cta),
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun RecordingItemCard(
    video: RecordedVideo,
    loadThumbnail: suspend (Uri) -> Bitmap?,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var thumbnail by remember(video.uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(video.uri, video.isAudioOnly) {
        if (!video.isAudioOnly) {
            thumbnail = loadThumbnail(video.uri)
        }
    }

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, OutlineHairline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("recording_card_${video.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (video.isAudioOnly) {
                AudioClipPreviewBanner(
                    seed = video.id,
                    durationMs = video.durationMs,
                    onPlay = onPlay
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .background(SurfaceElevated)
                        .clickable(onClick = onPlay),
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
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))
                                )
                            )
                    )

                    Surface(
                        shape = CircleShape,
                        color = AmoledBlack.copy(alpha = 0.80f),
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

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AmoledBlack.copy(alpha = 0.86f),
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
                        val specBadge = if (video.fps > 0) {
                            "${video.width}×${video.height} · ${video.fps} FPS"
                        } else {
                            "${video.width}×${video.height}"
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AmoledBlack.copy(alpha = 0.86f),
                            border = BorderStroke(1.dp, OutlineHairline),
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(12.dp)
                        ) {
                            Text(
                                text = specBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (video.fps >= 55) StudioEmerald else OpticalWhite,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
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
                    Text(
                        text = "${Formatters.formatFileSize(video.sizeBytes)} · ${Formatters.formatDate(video.dateAddedSec)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                        tint = RecordCrimson.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioClipPreviewBanner(
    seed: Long,
    durationMs: Long,
    onPlay: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(106.dp)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(SurfacePitch, SurfaceElevated.copy(alpha = 0.72f), SurfacePitch)
                )
            )
            .clickable(onClick = onPlay)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = OpticalWhite,
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(R.string.action_play),
                        tint = OnOpticalWhite,
                        modifier = Modifier.size(28.dp)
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
                        color = StudioEmeraldContainer,
                        border = BorderStroke(1.dp, StudioEmerald.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = StudioEmerald,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "M4A · 320k Stereo",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioEmerald
                            )
                        }
                    }

                    Text(
                        text = Formatters.formatDuration(durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = OpticalWhite
                    )
                }

                // Deterministic minimalist studio waveform graphic
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                ) {
                    val barCount = 34
                    val gap = 3.dp.toPx()
                    val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
                    val base = (seed and 0xFFFFL).toDouble() * 0.13
                    for (i in 0 until barCount) {
                        val wave = abs(sin(base + i * 0.58) * 0.65 + sin(base * 0.5 + i * 1.17) * 0.35)
                        val barH = (size.height * (0.22 + wave * 0.78)).toFloat()
                        val topY = (size.height - barH) * 0.5f
                        drawRoundRect(
                            color = if (i % 5 == 0) StudioEmerald.copy(alpha = 0.75f) else OutlineHighlight,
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
