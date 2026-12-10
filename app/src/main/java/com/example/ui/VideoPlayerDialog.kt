package com.example.ui

import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.view.Surface
import android.view.TextureView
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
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
import androidx.compose.runtime.mutableFloatStateOf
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
import com.example.ui.theme.OpticRecThemeTokens
import kotlinx.coroutines.delay

private val SPEED_STEPS = listOf(0.5f, 1.0f, 1.5f, 2.0f)

/**
 * Hardware-accelerated TextureView + MediaPlayer Studio Player.
 * Replaces legacy VideoView with silky variable-speed playback (0.5x–2.0x), Loop, Mute,
 * Lossless Trim, 1-Tap M4A Audio Extraction, and real decoded audio waveforms.
 */
@Composable
fun VideoPlayerDialog(
    video: RecordedVideo,
    isProcessingClip: Boolean,
    loadAudioWaveform: suspend (RecordedVideo, Int) -> List<Float>,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onTrim: () -> Unit,
    onExtractAudio: () -> Unit,
    onOpenExternal: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val context = LocalContext.current

    var mediaPlayerRef by remember { mutableStateOf<MediaPlayer?>(null) }
    var videoSurfaceRef by remember { mutableStateOf<Surface?>(null) }
    var isPrepared by remember { mutableStateOf(false) }

    var isPlaying by remember { mutableStateOf(true) }
    var isScrubbing by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var isLooping by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }

    var currentPosMs by remember { mutableIntStateOf(0) }
    var durationMs by remember { mutableIntStateOf(video.durationMs.toInt().coerceAtLeast(1000)) }
    var waveformPeaks by remember(video.uri) { mutableStateOf<List<Float>?>(null) }

    LaunchedEffect(video.uri, video.isAudioOnly) {
        if (video.isAudioOnly) {
            waveformPeaks = loadAudioWaveform(video, 48)
        }
    }

    fun applyMediaControls(mp: MediaPlayer) {
        val vol = if (isMuted) 0f else 1f
        runCatching { mp.setVolume(vol, vol) }
        runCatching { mp.isLooping = isLooping }
        runCatching {
            val params = PlaybackParams().setSpeed(playbackSpeed).setPitch(1.0f)
            mp.playbackParams = params
            if (!isPlaying && mp.isPlaying) {
                mp.pause()
            }
        }
    }

    DisposableEffect(video.uri) {
        val mp = MediaPlayer()
        mediaPlayerRef = mp
        runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(
                        if (video.isAudioOnly) AudioAttributes.CONTENT_TYPE_MUSIC
                        else AudioAttributes.CONTENT_TYPE_MOVIE
                    )
                    .build()
            )
            mp.setDataSource(context, video.uri)
            mp.setOnPreparedListener { prepared ->
                isPrepared = true
                if (prepared.duration > 0) durationMs = prepared.duration
                videoSurfaceRef?.let { s -> runCatching { prepared.setSurface(s) } }
                prepared.isLooping = isLooping
                val vol = if (isMuted) 0f else 1f
                prepared.setVolume(vol, vol)
                prepared.start()
                isPlaying = true
            }
            mp.setOnCompletionListener {
                if (!isLooping) {
                    isPlaying = false
                    currentPosMs = durationMs
                }
            }
            mp.prepareAsync()
        }.onFailure {
            isPlaying = false
        }

        onDispose {
            isPrepared = false
            mediaPlayerRef = null
            runCatching { mp.stop() }
            runCatching { mp.release() }
            runCatching { videoSurfaceRef?.release() }
            videoSurfaceRef = null
        }
    }

    LaunchedEffect(isPlaying, isScrubbing, mediaPlayerRef, isPrepared) {
        while (true) {
            val mp = mediaPlayerRef
            if (isPlaying && !isScrubbing && mp != null && isPrepared) {
                runCatching {
                    currentPosMs = mp.currentPosition
                    if (mp.duration > 0) durationMs = mp.duration
                }
            }
            delay(80L)
        }
    }

    fun seekToPosition(posMs: Int) {
        val clamped = posMs.coerceIn(0, durationMs)
        currentPosMs = clamped
        val mp = mediaPlayerRef ?: return
        if (!isPrepared) return
        runCatching { mp.seekTo(clamped.toLong(), MediaPlayer.SEEK_CLOSEST) }
            .onFailure { runCatching { mp.seekTo(clamped) } }
    }

    fun togglePlayback() {
        val mp = mediaPlayerRef ?: return
        if (!isPrepared) return
        if (isPlaying) {
            runCatching { mp.pause() }
            isPlaying = false
        } else {
            if (currentPosMs >= durationMs - 250) {
                seekToPosition(0)
            }
            runCatching {
                mp.start()
                applyMediaControls(mp)
            }
            isPlaying = true
        }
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
                .background(palette.amoledBlack)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Top Studio Bar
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
                        .padding(horizontal = 6.dp)
                ) {
                    Text(
                        text = stripMediaExtension(video.displayName),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = if (video.isAudioOnly) {
                        val fmt = if (video.isLosslessWav) "WAV Lossless · 48 kHz" else "M4A Stereo · 48 kHz"
                        "$fmt · ${Formatters.formatFileSize(video.sizeBytes)}"
                    } else {
                        val fpsPart = if (video.fps > 0) " · ${video.fps} FPS" else ""
                        val codecPart = if (video.codecLabel.isNotBlank()) " · ${video.codecLabel}" else ""
                        "${video.width}×${video.height}$fpsPart$codecPart · ${Formatters.formatFileSize(video.sizeBytes)}"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!video.isAudioOnly) {
                    IconButton(
                        onClick = onTrim,
                        enabled = !isProcessingClip && video.durationMs >= 1000L,
                        modifier = Modifier.testTag("player_trim_button")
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
                        modifier = Modifier.testTag("player_extract_audio_button")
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
                        tint = palette.opticalWhite
                    )
                }
            }

            if (video.isAudioOnly) {
                AudioStudioViewport(
                    video = video,
                    peaks = waveformPeaks,
                    isPlaying = isPlaying,
                    progress = if (durationMs > 0) (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                    onTogglePlayback = { togglePlayback() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 18.dp)
                )
            } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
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
                                TextureView(ctx).apply {
                                    isOpaque = false
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                            val surf = Surface(st)
                                            videoSurfaceRef?.release()
                                            videoSurfaceRef = surf
                                            runCatching { mediaPlayerRef?.setSurface(surf) }
                                        }

                                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                            runCatching { mediaPlayerRef?.setSurface(null) }
                                            runCatching { videoSurfaceRef?.release() }
                                            videoSurfaceRef = null
                                            return true
                                        }

                                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // Precision Scrubber + Studio Transport Deck
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = palette.surfaceCard,
                border = BorderStroke(1.dp, palette.outlineHairline),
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
                            thumbColor = palette.opticalWhite,
                            activeTrackColor = palette.opticalCyan,
                            inactiveTrackColor = palette.outlineHairline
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

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Speed Cycle Pill (0.5x / 1.0x / 1.5x / 2.0x)
                        Surface(
                            onClick = {
                                val nextIdx = (SPEED_STEPS.indexOf(playbackSpeed) + 1) % SPEED_STEPS.size
                                playbackSpeed = SPEED_STEPS[nextIdx]
                                mediaPlayerRef?.let { mp -> if (isPrepared) applyMediaControls(mp) }
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (playbackSpeed != 1.0f) palette.opticalCyanContainer else palette.surfacePitch,
                            border = BorderStroke(
                                1.dp,
                                if (playbackSpeed != 1.0f) palette.opticalCyan.copy(alpha = 0.5f) else palette.outlineSubtle
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("player_speed_button")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${playbackSpeed}×",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (playbackSpeed != 1.0f) palette.opticalCyan else palette.opticalWhite
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(
                                onClick = { seekToPosition(currentPosMs - 5_000) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("player_rewind_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Replay5,
                                    contentDescription = stringResource(R.string.action_rewind),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(25.dp)
                                )
                            }

                            Surface(
                                onClick = { togglePlayback() },
                                shape = CircleShape,
                                color = palette.opticalWhite,
                                modifier = Modifier
                                    .size(54.dp)
                                    .testTag("player_play_pause_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(
                                            if (isPlaying) R.string.action_pause else R.string.action_play
                                        ),
                                        tint = palette.onOpticalWhite,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }

                            IconButton(
                                onClick = { seekToPosition(currentPosMs + 5_000) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("player_forward_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Forward5,
                                    contentDescription = stringResource(R.string.action_forward),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(25.dp)
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    isLooping = !isLooping
                                    mediaPlayerRef?.let { mp -> if (isPrepared) mp.isLooping = isLooping }
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("player_loop_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Repeat,
                                    contentDescription = stringResource(R.string.action_loop_toggle),
                                    tint = if (isLooping) palette.opticalCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            IconButton(
                                onClick = {
                                    isMuted = !isMuted
                                    mediaPlayerRef?.let { mp ->
                                        if (isPrepared) {
                                            val v = if (isMuted) 0f else 1f
                                            runCatching { mp.setVolume(v, v) }
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("player_mute_button")
                            ) {
                                Icon(
                                    imageVector = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = stringResource(R.string.action_mute_toggle),
                                    tint = if (isMuted) palette.studioAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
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
    video: RecordedVideo,
    peaks: List<Float>?,
    isPlaying: Boolean,
    progress: Float,
    onTogglePlayback: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = OpticRecThemeTokens.palette
    val accent = if (video.isLosslessWav) palette.opticalCyan else palette.studioEmerald
    val container = if (video.isLosslessWav) palette.opticalCyanContainer else palette.studioEmeraldContainer
    val formatBadge = if (video.isLosslessWav) {
        "WAV Lossless PCM · 48 kHz 16-bit Stereo"
    } else {
        "M4A AAC-LC · 48 kHz Stereo Studio"
    }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = palette.surfaceCard,
        border = BorderStroke(1.dp, palette.outlineHairline),
        modifier = modifier.clickable { onTogglePlayback() }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.radialGradient(colors = listOf(accent.copy(alpha = 0.12f), Color.Transparent)))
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
                        AudioPulseHalo(color = accent)
                    }
                    Surface(
                        shape = CircleShape,
                        color = palette.surfaceElevated,
                        border = BorderStroke(1.5.dp, if (isPlaying) accent else palette.outlineHighlight),
                        modifier = Modifier.size(104.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = if (isPlaying) accent else palette.opticalWhite,
                                modifier = Modifier.size(46.dp)
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = container,
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = formatBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }

                // Real hardware-decoded audio waveform visualizer
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                ) {
                    val barCount = peaks?.size ?: 48
                    val gap = 3.dp.toPx()
                    val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2.5f)
                    val activeCutoff = (progress * barCount).toInt()
                    for (i in 0 until barCount) {
                        val amp = peaks?.getOrNull(i) ?: 0.18f
                        val barH = (size.height * amp).coerceAtLeast(4.dp.toPx())
                        val topY = (size.height - barH) * 0.5f
                        drawRoundRect(
                            color = if (i <= activeCutoff) accent else palette.outlineHighlight,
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
private fun AudioPulseHalo(color: Color) {
    val transition = rememberInfiniteTransition(label = "audio_halo")
    val alpha by transition.animateFloat(
        initialValue = 0.16f,
        targetValue = 0.44f,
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
            .background(color.copy(alpha = alpha * 0.35f))
    )
}
