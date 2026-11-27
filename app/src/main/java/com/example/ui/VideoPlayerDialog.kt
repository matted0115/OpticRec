package com.example.ui

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.widget.VideoView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.model.RecordedVideo
import com.example.ui.theme.AmoledBlack
import com.example.ui.theme.OnOpticalWhite
import com.example.ui.theme.OpticalWhite
import com.example.ui.theme.OutlineHairline
import com.example.ui.theme.OutlineHighlight
import com.example.ui.theme.StudioEmerald
import com.example.ui.theme.StudioEmeraldContainer
import com.example.ui.theme.SurfaceCard
import com.example.ui.theme.SurfaceElevated
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun VideoPlayerDialog(
    video: RecordedVideo,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit
) {
    val context = LocalContext.current
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }
    var audioPlayerRef by remember { mutableStateOf<MediaPlayer?>(null) }
    var audioPrepared by remember { mutableStateOf(false) }

    var isPlaying by remember { mutableStateOf(true) }
    var isScrubbing by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableIntStateOf(0) }
    var durationMs by remember { mutableIntStateOf(video.durationMs.toInt().coerceAtLeast(1000)) }

    // Manage dedicated MediaPlayer for Audio-Only (.m4a) clips
    DisposableEffect(video.uri, video.isAudioOnly) {
        if (video.isAudioOnly) {
            val mp = MediaPlayer()
            audioPlayerRef = mp
            runCatching {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                mp.setDataSource(context, video.uri)
                mp.setOnPreparedListener { prepared ->
                    audioPrepared = true
                    if (prepared.duration > 0) durationMs = prepared.duration
                    prepared.start()
                    isPlaying = true
                }
                mp.setOnCompletionListener {
                    isPlaying = false
                    currentPosMs = durationMs
                }
                mp.prepareAsync()
            }.onFailure {
                isPlaying = false
            }
            onDispose {
                audioPrepared = false
                audioPlayerRef = null
                runCatching { mp.stop() }
                runCatching { mp.release() }
            }
        } else {
            onDispose {
                runCatching { videoViewRef?.stopPlayback() }
            }
        }
    }

    LaunchedEffect(isPlaying, isScrubbing, videoViewRef, audioPlayerRef, audioPrepared) {
        while (true) {
            if (isPlaying && !isScrubbing) {
                if (video.isAudioOnly) {
                    val mp = audioPlayerRef
                    if (mp != null && audioPrepared) {
                        runCatching {
                            currentPosMs = mp.currentPosition
                            if (mp.duration > 0) durationMs = mp.duration
                        }
                    }
                } else {
                    val vv = videoViewRef
                    if (vv != null) {
                        runCatching {
                            currentPosMs = vv.currentPosition
                            if (vv.duration > 0) durationMs = vv.duration
                        }
                    }
                }
            }
            delay(140L)
        }
    }

    fun seekToPosition(posMs: Int) {
        val clamped = posMs.coerceIn(0, durationMs)
        currentPosMs = clamped
        if (video.isAudioOnly) {
            if (audioPrepared) runCatching { audioPlayerRef?.seekTo(clamped) }
        } else {
            videoViewRef?.seekTo(clamped)
        }
    }

    fun togglePlayback() {
        if (video.isAudioOnly) {
            val mp = audioPlayerRef ?: return
            if (!audioPrepared) return
            if (isPlaying) {
                runCatching { mp.pause() }
                isPlaying = false
            } else {
                if (currentPosMs >= durationMs - 250) {
                    runCatching { mp.seekTo(0) }
                    currentPosMs = 0
                }
                runCatching { mp.start() }
                isPlaying = true
            }
        } else {
            val vv = videoViewRef ?: return
            if (isPlaying) {
                vv.pause()
                isPlaying = false
            } else {
                if (currentPosMs >= durationMs - 250) {
                    vv.seekTo(0)
                    currentPosMs = 0
                }
                vv.start()
                isPlaying = true
            }
        }
    }

    fun seekRelative(deltaMs: Int) {
        seekToPosition(currentPosMs + deltaMs)
    }

    val aspectRatio = remember(video.width, video.height) {
        if (video.width > 0 && video.height > 0) {
            (video.width.toFloat() / video.height.toFloat()).coerceIn(0.35f, 2.6f)
        } else {
            9f / 16f
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(AmoledBlack)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("player_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_cancel),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                ) {
                    Text(
                        text = video.displayName
                            .removeSuffix(".mp4")
                            .removeSuffix(".MP4")
                            .removeSuffix(".m4a")
                            .removeSuffix(".M4A"),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = if (video.isAudioOnly) {
                        "M4A Stereo · 48 kHz · ${Formatters.formatFileSize(video.sizeBytes)}"
                    } else {
                        val fpsSuffix = if (video.fps > 0) " · ${video.fps} FPS" else ""
                        "${video.width}×${video.height}$fpsSuffix · ${Formatters.formatFileSize(video.sizeBytes)}"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onShare,
                    modifier = Modifier.testTag("player_share_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = stringResource(R.string.action_share),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(
                    onClick = onOpenExternal,
                    modifier = Modifier.testTag("player_open_external_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = stringResource(
                            if (video.isAudioOnly) R.string.action_open_external_audio else R.string.action_open_external
                        ),
                        tint = OpticalWhite
                    )
                }
            }

            if (video.isAudioOnly) {
                AudioStudioViewport(
                    seed = video.id,
                    isPlaying = isPlaying,
                    progress = if (durationMs > 0) (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                    onTogglePlayback = { togglePlayback() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 18.dp)
                )
            } else {
                // Video Viewport (exact aspect-fit for both Portrait and Landscape captures)
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val containerRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 1f
                    val fittedWidth = if (aspectRatio > containerRatio) maxWidth else maxHeight * aspectRatio
                    val fittedHeight = if (aspectRatio > containerRatio) maxWidth / aspectRatio else maxHeight

                    Box(
                        modifier = Modifier
                            .width(fittedWidth)
                            .height(fittedHeight)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color.Black)
                            .clickable { togglePlayback() },
                        contentAlignment = Alignment.Center
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    setVideoURI(video.uri)
                                    setOnPreparedListener { mp ->
                                        durationMs = mp.duration.coerceAtLeast(1000)
                                        mp.isLooping = false
                                        start()
                                        isPlaying = true
                                    }
                                    setOnCompletionListener {
                                        isPlaying = false
                                        currentPosMs = durationMs
                                    }
                                    videoViewRef = this
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // Precision Playback Scrubber & Transport Controls
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, OutlineHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)
                ) {
                    Slider(
                        value = currentPosMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                        onValueChange = { pos ->
                            isScrubbing = true
                            currentPosMs = pos.toInt()
                        },
                        onValueChangeFinished = {
                            seekToPosition(currentPosMs)
                            isScrubbing = false
                        },
                        valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = OpticalWhite,
                            activeTrackColor = OpticalWhite,
                            inactiveTrackColor = OutlineHairline
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = Formatters.formatDuration(currentPosMs.toLong()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = Formatters.formatDuration(durationMs.toLong()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { seekRelative(-5_000) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("player_rewind_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Replay5,
                                contentDescription = stringResource(R.string.action_rewind),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(26.dp)
                            )
                        }

                        Spacer(modifier = Modifier.padding(horizontal = 10.dp))

                        Surface(
                            onClick = { togglePlayback() },
                            shape = CircleShape,
                            color = OpticalWhite,
                            modifier = Modifier
                                .size(54.dp)
                                .testTag("player_play_pause_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) {
                                        stringResource(R.string.action_pause)
                                    } else {
                                        stringResource(R.string.action_play)
                                    },
                                    tint = OnOpticalWhite,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.padding(horizontal = 10.dp))

                        IconButton(
                            onClick = { seekRelative(5_000) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("player_forward_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Forward5,
                                contentDescription = stringResource(R.string.action_forward),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
private fun AudioStudioViewport(
    seed: Long,
    isPlaying: Boolean,
    progress: Float,
    onTogglePlayback: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, OutlineHairline),
        modifier = modifier.clickable { onTogglePlayback() }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(StudioEmerald.copy(alpha = 0.11f), Color.Transparent)
                    )
                )
                .padding(horizontal = 24.dp, vertical = 28.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isPlaying) {
                        AudioPulseHalo()
                    }
                    Surface(
                        shape = CircleShape,
                        color = SurfaceElevated,
                        border = BorderStroke(1.5.dp, if (isPlaying) StudioEmerald else OutlineHighlight),
                        modifier = Modifier.size(104.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = if (isPlaying) StudioEmerald else OpticalWhite,
                                modifier = Modifier.size(46.dp)
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = StudioEmeraldContainer,
                    border = BorderStroke(1.dp, StudioEmerald.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = "M4A AAC-LC · 48 kHz Stereo · 320 kbps",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioEmerald,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }

                // Studio Waveform Scrubber Visualizer
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                ) {
                    val barCount = 44
                    val gap = 3.5.dp.toPx()
                    val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2.5f)
                    val base = (seed and 0xFFFFL).toDouble() * 0.17
                    val activeCutoff = (progress * barCount).toInt()
                    for (i in 0 until barCount) {
                        val amp = abs(sin(base + i * 0.47) * 0.62 + sin(base * 0.7 + i * 1.13) * 0.38)
                        val barH = (size.height * (0.18 + amp * 0.82)).toFloat()
                        val topY = (size.height - barH) * 0.5f
                        drawRoundRect(
                            color = if (i <= activeCutoff) StudioEmerald else OutlineHighlight,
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

@Composable
private fun AudioPulseHalo() {
    val transition = rememberInfiniteTransition(label = "audio_halo")
    val alpha by transition.animateFloat(
        initialValue = 0.16f,
        targetValue = 0.42f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "halo_alpha"
    )
    Box(
        modifier = Modifier
            .size(134.dp)
            .clip(CircleShape)
            .background(StudioEmerald.copy(alpha = alpha * 0.35f))
    )
}
