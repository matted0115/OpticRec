package com.example.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.RecordedVideo
import com.example.ui.theme.OpticRecThemeTokens

private enum class LibraryFilter { ALL, VIDEO, AUDIO }

private enum class LibrarySort(val label: String) {
    NEWEST("Newest"),
    LARGEST("Largest"),
    LONGEST("Longest")
}

@Composable
fun LibraryScreen(
    recordings: List<RecordedVideo>,
    isLoading: Boolean,
    isProcessingClip: Boolean,
    loadThumbnail: suspend (Uri) -> Bitmap?,
    loadAudioWaveform: suspend (RecordedVideo, Int) -> List<Float>,
    onRefresh: () -> Unit,
    onPlayVideo: (RecordedVideo) -> Unit,
    onShareVideo: (RecordedVideo) -> Unit,
    onTrimVideo: (RecordedVideo) -> Unit,
    onExtractAudio: (RecordedVideo) -> Unit,
    onRenameVideo: (RecordedVideo, String) -> Unit,
    onDeleteVideo: (RecordedVideo) -> Unit,
    onDeleteBatch: (List<RecordedVideo>) -> Unit,
    onNavigateToCapture: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    var pendingDelete by remember { mutableStateOf<RecordedVideo?>(null) }
    var pendingBatchDelete by remember { mutableStateOf(false) }
    var pendingRename by remember { mutableStateOf<RecordedVideo?>(null) }

    var selectedFilter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var sortMode by rememberSaveable { mutableStateOf(LibrarySort.NEWEST) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val hasAudioClips = remember(recordings) { recordings.any { it.isAudioOnly } }
    val hasVideoClips = remember(recordings) { recordings.any { !it.isAudioOnly } }
    val showFilterBar = hasAudioClips && hasVideoClips
    val activeFilter = if (showFilterBar) selectedFilter else LibraryFilter.ALL

    val filteredRecordings = remember(recordings, activeFilter, sortMode, searchQuery) {
        val q = searchQuery.trim()
        recordings
            .asSequence()
            .filter { clip ->
                when (activeFilter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.VIDEO -> !clip.isAudioOnly
                    LibraryFilter.AUDIO -> clip.isAudioOnly
                }
            }
            .filter { clip ->
                q.isEmpty() || clip.displayName.contains(q, ignoreCase = true) ||
                    clip.codecLabel.contains(q, ignoreCase = true)
            }
            .let { seq ->
                when (sortMode) {
                    LibrarySort.NEWEST -> seq.sortedByDescending { it.dateAddedSec }
                    LibrarySort.LARGEST -> seq.sortedByDescending { it.sizeBytes }
                    LibrarySort.LONGEST -> seq.sortedByDescending { it.durationMs }
                }
            }
            .toList()
    }
    val totalBytes = remember(filteredRecordings) { filteredRecordings.sumOf { it.sizeBytes } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.amoledBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (selectionMode) "${selectedIds.size} Selected" else stringResource(R.string.library_title),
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

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (selectionMode) {
                        if (selectedIds.isNotEmpty()) {
                            Surface(
                                onClick = { pendingBatchDelete = true },
                                shape = CircleShape,
                                color = palette.recordCrimsonContainer,
                                border = BorderStroke(1.dp, palette.recordCrimson.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("batch_delete_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete selected",
                                        tint = palette.recordCrimson,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }
                        }
                        Surface(
                            onClick = {
                                selectionMode = false
                                selectedIds = emptySet()
                            },
                            shape = CircleShape,
                            color = palette.surfaceCard,
                            border = BorderStroke(1.dp, palette.outlineHairline),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("exit_selection_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Exit selection",
                                    tint = palette.opticalWhite,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    } else {
                        if (recordings.isNotEmpty()) {
                            Surface(
                                onClick = { selectionMode = true },
                                shape = CircleShape,
                                color = palette.surfaceCard,
                                border = BorderStroke(1.dp, palette.outlineHairline),
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("library_select_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Checklist,
                                        contentDescription = stringResource(R.string.action_select),
                                        tint = palette.opticalWhite,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                        Surface(
                            onClick = onRefresh,
                            shape = CircleShape,
                            color = palette.surfaceCard,
                            border = BorderStroke(1.dp, palette.outlineHairline),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("library_refresh_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Refresh recordings",
                                    tint = palette.opticalWhite,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = isProcessingClip) {
                LinearProgressIndicator(
                    color = palette.opticalCyan,
                    trackColor = palette.surfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                )
            }

            // Search + Sort Toolbar (visible when clips exist)
            if (recordings.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.library_search_hint),
                                style = MaterialTheme.typography.bodySmall
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Clear search",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else null,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = palette.surfacePitch,
                            unfocusedContainerColor = palette.surfacePitch,
                            focusedBorderColor = palette.opticalCyan,
                            unfocusedBorderColor = palette.outlineSubtle
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("library_search_input")
                    )

                    Surface(
                        onClick = {
                            val entries = LibrarySort.entries
                            sortMode = entries[(sortMode.ordinal + 1) % entries.size]
                        },
                        shape = RoundedCornerShape(16.dp),
                        color = palette.surfaceCard,
                        border = BorderStroke(1.dp, palette.outlineHairline),
                        modifier = Modifier
                            .heightIn(min = 52.dp)
                            .testTag("library_sort_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Sort,
                                contentDescription = "Sort order",
                                tint = palette.opticalCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = sortMode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.opticalWhite
                            )
                        }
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
                Spacer(modifier = Modifier.height(12.dp))
            }

            when {
                recordings.isEmpty() && !isLoading -> {
                    EmptyLibraryView(
                        onCaptureClick = onNavigateToCapture,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                }
                filteredRecordings.isEmpty() && !isLoading -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.library_no_search_results),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(filteredRecordings, key = { "${if (it.isAudioOnly) "a" else "v"}_${it.id}" }) { clip ->
                            val isSelected = clip.id in selectedIds
                            RecordingItemCard(
                                video = clip,
                                isSelectionMode = selectionMode,
                                isSelected = isSelected,
                                isProcessingClip = isProcessingClip,
                                loadThumbnail = loadThumbnail,
                                loadAudioWaveform = loadAudioWaveform,
                                onPlay = { onPlayVideo(clip) },
                                onToggleSelect = {
                                    selectedIds = if (isSelected) selectedIds - clip.id else selectedIds + clip.id
                                },
                                onLongPress = {
                                    selectionMode = true
                                    selectedIds = selectedIds + clip.id
                                },
                                onShare = { onShareVideo(clip) },
                                onTrim = { onTrimVideo(clip) },
                                onExtractAudio = { onExtractAudio(clip) },
                                onRename = { pendingRename = clip },
                                onDelete = { pendingDelete = clip }
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { clip ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = palette.surfaceCard,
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
                    Text(text = stringResource(R.string.action_delete), color = palette.recordCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (pendingBatchDelete) {
        val toDelete = recordings.filter { it.id in selectedIds }
        AlertDialog(
            onDismissRequest = { pendingBatchDelete = false },
            containerColor = palette.surfaceCard,
            title = { Text(text = "Delete ${toDelete.size} recordings?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text = "These recordings will be permanently removed from your device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteBatch(toDelete)
                        pendingBatchDelete = false
                        selectionMode = false
                        selectedIds = emptySet()
                    },
                    modifier = Modifier.testTag("confirm_batch_delete_button")
                ) {
                    Text(text = stringResource(R.string.action_delete), color = palette.recordCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBatchDelete = false }) {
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
            containerColor = palette.surfaceCard,
            title = { Text(text = stringResource(R.string.dialog_rename_title), style = MaterialTheme.typography.titleLarge) },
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
                    Text(text = stringResource(R.string.action_save), color = palette.opticalWhite)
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

@Composable
private fun EmptyLibraryView(
    onCaptureClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    Column(
        modifier = modifier.padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = palette.surfaceCard,
            border = BorderStroke(1.dp, palette.outlineHairline),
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
                            Brush.verticalGradient(listOf(Color.Transparent, palette.amoledBlack.copy(alpha = 0.65f)))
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
                containerColor = palette.opticalWhite,
                contentColor = palette.onOpticalWhite
            ),
            modifier = Modifier
                .heightIn(min = 50.dp)
                .testTag("empty_library_capture_cta")
        ) {
            Icon(
                imageVector = Icons.Rounded.FiberManualRecord,
                contentDescription = null,
                tint = palette.recordCrimson,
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
