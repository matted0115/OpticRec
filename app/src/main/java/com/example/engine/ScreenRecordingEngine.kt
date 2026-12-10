package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.example.data.RecordingsRepository
import com.example.model.AudioQualityOption
import com.example.model.AudioSourceOption
import com.example.model.FramePacingMode
import com.example.model.ResolvedEncoderConfig
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Modular, zero-copy GPU Surface AV1 / H.265 (HEVC) / H.264 (AVC) + Studio Stereo Audio engine.
 *
 * Key engineering improvements:
 * - Delegates all 48 kHz audio capture, mono-to-stereo centering, gain mixing, and Tanh limiting to [StudioAudioCapture].
 * - Fixes pause/resume A/V lip-sync drift by gating audio muxing on `!awaitKeyFrameAfterResume`
 *   and advancing audio PTS strictly from muxed AAC samples.
 * - Fixes FPS fallback tracking so `actualFps` always matches the exact configured encoder rate.
 * - Tracks real-time measured FPS and live bitrate (kbps) for HUD telemetry.
 * - Supports Direct Zero-Copy Surface as well as GLES 3.0 CFR Sync Lock & 480 DPI Sharpness Boost.
 */
class ScreenRecordingEngine(
    private val context: Context,
    private val mediaProjection: MediaProjection,
    private val encoderConfig: ResolvedEncoderConfig,
    private val audioSource: AudioSourceOption,
    private val audioQuality: AudioQualityOption = AudioQualityOption.AAC_320,
    private val internalGain: Float = 1.0f,
    private val micGain: Float = 1.0f,
    private val framePacingMode: FramePacingMode = FramePacingMode.ZERO_COPY_VFR,
    private val gpuSharpnessBoost: Boolean = false,
    private val onSystemProjectionStopped: () -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "OpticRecVideoEngine"
        private const val VIDEO_DEQUEUE_TIMEOUT_US = 4_000L
        private const val AUDIO_DEQUEUE_TIMEOUT_US = 8_000L
        private const val SHUTDOWN_EOS_DEADLINE_MS = 1_200L
    }

    private val isRunning = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val awaitKeyFrameAfterResume = AtomicBoolean(false)

    private val bytesWritten = AtomicLong(0L)
    private val measuredFpsAtomic = AtomicInteger(0)
    private val liveBitrateKbpsAtomic = AtomicInteger(0)

    private val muxerLock = Any()
    private var mediaMuxer: MediaMuxer? = null
    @Volatile private var muxerStarted = false
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    @Volatile private var expectsAudioTrack = false
    @Volatile private var videoFramesMuxed = 0L
    @Volatile private var maxVideoPtsUs = 0L

    private var videoEncoder: MediaCodec? = null
    private var videoInputSurface: Surface? = null
    private var glFramePacer: GlSurfaceFramePacer? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var audioCapture: StudioAudioCapture? = null
    private var audioEncoder: MediaCodec? = null
    @Volatile private var audioSamplesMuxed = 0L

    private var outputUri: Uri? = null
    private var outputPfd: ParcelFileDescriptor? = null

    private var videoDrainThread: Thread? = null
    private var audioDrainThread: Thread? = null

    private var projectionCallback: MediaProjection.Callback? = null

    var actualWidth: Int = encoderConfig.width
        private set
    var actualHeight: Int = encoderConfig.height
        private set
    var actualFps: Int = encoderConfig.fps
        private set
    var activeCodecLabel: String = encoderConfig.codecDisplayLabel
        private set
    var activePipelineLabel: String = "Direct"
        private set

    fun isPaused(): Boolean = isPaused.get()
    fun getBytesWritten(): Long = bytesWritten.get()
    fun getMeasuredFps(): Int = measuredFpsAtomic.get()
    fun getLiveBitrateKbps(): Int = liveBitrateKbpsAtomic.get()
    fun getAudioLevelLeft(): Float = if (isPaused.get()) 0f else (audioCapture?.getLevelLeft() ?: 0f)
    fun getAudioLevelRight(): Float = if (isPaused.get()) 0f else (audioCapture?.getLevelRight() ?: 0f)
    fun getAudioLevel(): Float = max(getAudioLevelLeft(), getAudioLevelRight())

    fun start() {
        check(isRunning.compareAndSet(false, true)) { "ScreenRecordingEngine already started" }
        try {
            registerProjectionCallback()
            prepareOutputFile()
            val encResult = configureVideoEncoderWithFallbacks()
            videoEncoder = encResult.codec
            actualWidth = encResult.displayWidth
            actualHeight = encResult.displayHeight
            actualFps = encResult.fps
            activeCodecLabel = encResult.codecLabel

            val inputSurface = encResult.codec.createInputSurface()
            videoInputSurface = inputSurface
            encResult.codec.start()

            val needsGlPipeline = encResult.rotationDegrees != 0 ||
                framePacingMode == FramePacingMode.CFR_SYNC_LOCK ||
                gpuSharpnessBoost

            val vdSurface: Surface = if (needsGlPipeline) {
                val pacer = GlSurfaceFramePacer(
                    codecInputSurface = inputSurface,
                    captureWidth = encResult.displayWidth,
                    captureHeight = encResult.displayHeight,
                    encoderWidth = encResult.encoderWidth,
                    encoderHeight = encResult.encoderHeight,
                    targetFps = encResult.fps,
                    rotationDegrees = encResult.rotationDegrees,
                    enforceConstantFrameRate = framePacingMode == FramePacingMode.CFR_SYNC_LOCK,
                    enableSharpnessBoost = gpuSharpnessBoost
                )
                glFramePacer = pacer
                val glSurf = pacer.start()
                activePipelineLabel = buildString {
                    append(if (pacer.isGlEs3Active) "GLES 3.0" else "GLES 2.0")
                    if (framePacingMode == FramePacingMode.CFR_SYNC_LOCK) append(" CFR")
                    if (gpuSharpnessBoost) append(" Sharp")
                    if (encResult.rotationDegrees == 90) append(" 90°")
                }
                glSurf
            } else {
                activePipelineLabel = "Zero-Copy Direct"
                inputSurface
            }

            if (encResult.rotationDegrees != 0) {
                runCatching { mediaMuxer?.setOrientationHint(encResult.rotationDegrees) }
            }

            setupAudioPipelineIfRequested()

            virtualDisplay = mediaProjection.createVirtualDisplay(
                "OpticRecDisplay",
                encResult.displayWidth,
                encResult.displayHeight,
                encoderConfig.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                vdSurface,
                null,
                null
            ) ?: throw IllegalStateException("Unable to create VirtualDisplay")

            videoDrainThread = thread(name = "OpticRec-VideoDrain") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                runVideoDrainLoop(encResult.codec)
            }

            val cap = audioCapture
            val aEnc = audioEncoder
            if (cap != null && aEnc != null) {
                audioDrainThread = thread(name = "OpticRec-AudioDrain") {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    runAudioDrainLoop(aEnc)
                }
                cap.start(
                    onPcmChunk = { pcm, len -> feedAudioEncoder(aEnc, pcm, len) },
                    onFinished = { signalAudioEos(aEnc) }
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start ScreenRecordingEngine", e)
            stopAndFinalize(deleteIncomplete = true)
            throw e
        }
    }

    fun pause() {
        if (!isRunning.get() || !isPaused.compareAndSet(false, true)) return
        audioCapture?.setPaused(true)
        glFramePacer?.setPaused(true)
        if (glFramePacer == null) {
            runCatching {
                videoEncoder?.setParameters(Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 1)
                })
            }
        }
    }

    fun resume() {
        if (!isRunning.get() || !isPaused.compareAndSet(true, false)) return
        awaitKeyFrameAfterResume.set(true)
        glFramePacer?.setPaused(false)
        if (glFramePacer == null) {
            runCatching {
                videoEncoder?.setParameters(Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 0)
                })
            }
        }
        runCatching {
            videoEncoder?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        }
        audioCapture?.setPaused(false)
    }

    fun stopAndFinalize(deleteIncomplete: Boolean): Uri? {
        isRunning.set(false)
        isPaused.set(false)

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { glFramePacer?.stopAndRelease() }
        glFramePacer = null

        runCatching { audioCapture?.stopAndRelease() }
        audioCapture = null

        runCatching { videoEncoder?.signalEndOfInputStream() }

        runCatching { videoDrainThread?.join(SHUTDOWN_EOS_DEADLINE_MS) }
        runCatching { audioDrainThread?.join(SHUTDOWN_EOS_DEADLINE_MS) }
        videoDrainThread = null
        audioDrainThread = null

        runCatching { videoEncoder?.stop() }
        runCatching { videoEncoder?.release() }
        videoEncoder = null

        runCatching { videoInputSurface?.release() }
        videoInputSurface = null

        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        audioEncoder = null

        var muxerCleanStop = false
        synchronized(muxerLock) {
            if (muxerStarted) {
                runCatching {
                    mediaMuxer?.stop()
                    muxerCleanStop = true
                }.onFailure { Log.w(TAG, "MediaMuxer stop failed", it) }
            }
            runCatching { mediaMuxer?.release() }
            mediaMuxer = null
            muxerStarted = false
        }

        projectionCallback?.let { cb -> runCatching { mediaProjection.unregisterCallback(cb) } }
        projectionCallback = null
        runCatching { mediaProjection.stop() }

        runCatching { outputPfd?.close() }
        outputPfd = null

        val uri = outputUri
        outputUri = null
        val savedValid = !deleteIncomplete && muxerCleanStop && videoFramesMuxed > 0L && uri != null

        if (savedValid) {
            val finalizeValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
                put(MediaStore.Video.Media.WIDTH, actualWidth)
                put(MediaStore.Video.Media.HEIGHT, actualHeight)
                if (maxVideoPtsUs > 0L) {
                    put(MediaStore.Video.Media.DURATION, maxVideoPtsUs / 1000L)
                }
            }
            runCatching { context.contentResolver.update(uri, finalizeValues, null, null) }
            return uri
        } else {
            if (uri != null) {
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
            return null
        }
    }

    private fun registerProjectionCallback() {
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                if (isRunning.get()) {
                    onSystemProjectionStopped()
                }
            }
        }
        projectionCallback = cb
        mediaProjection.registerCallback(cb, Handler(Looper.getMainLooper()))
    }

    private fun prepareOutputFile() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "OpticRec_$stamp.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(
                MediaStore.Video.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MOVIES}/${RecordingsRepository.ALBUM_FOLDER}"
            )
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Failed to create MediaStore video entry")
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IllegalStateException("Failed to open video file descriptor")
        outputUri = uri
        outputPfd = pfd
        mediaMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    private data class ConfiguredVideoResult(
        val codec: MediaCodec,
        val displayWidth: Int,
        val displayHeight: Int,
        val encoderWidth: Int,
        val encoderHeight: Int,
        val rotationDegrees: Int,
        val fps: Int,
        val codecLabel: String
    )

    private fun configureVideoEncoderWithFallbacks(): ConfiguredVideoResult {
        val cfg = encoderConfig
        val baseLabel = cfg.codecDisplayLabel
        val attempts = listOf(
            // Tier 1: Exact requested hardware config (full profile/level + VBR + BT.709)
            EncoderAttempt(cfg.codecName, cfg.mimeType, baseLabel, cfg.width, cfg.height, cfg.encoderWidth, cfg.encoderHeight, cfg.rotationDegrees, cfg.fps, cfg.bitrateBps, useProfile = true, useVbr = cfg.supportsVbr),
            // Tier 2: Same resolution/FPS without explicit profile/level or bitrate mode hint
            EncoderAttempt(cfg.codecName, cfg.mimeType, baseLabel, cfg.width, cfg.height, cfg.encoderWidth, cfg.encoderHeight, cfg.rotationDegrees, cfg.fps, cfg.bitrateBps, useProfile = false, useVbr = false),
            // Tier 3: Step down FPS cleanly (fixes operator precedence bug -> actualFps matches configured FPS)
            EncoderAttempt(cfg.codecName, cfg.mimeType, baseLabel, cfg.width, cfg.height, cfg.encoderWidth, cfg.encoderHeight, cfg.rotationDegrees, cfg.fps.coerceAtMost(60), (cfg.bitrateBps * 0.85).roundToInt(), useProfile = false, useVbr = false),
            // Tier 4: Universal H.264 60 FPS hardware fallback
            EncoderAttempt("", MediaFormat.MIMETYPE_VIDEO_AVC, "H.264 HW", cfg.width, cfg.height, cfg.width, cfg.height, 0, cfg.fps.coerceAtMost(60), (cfg.bitrateBps * 0.8).roundToInt().coerceAtLeast(6_000_000), useProfile = false, useVbr = false)
        )

        var lastError: Throwable? = null
        for (attempt in attempts) {
            val created = runCatching {
                val codec = if (attempt.codecName.isNotBlank()) {
                    MediaCodec.createByCodecName(attempt.codecName)
                } else {
                    MediaCodec.createEncoderByType(attempt.mime)
                }
                try {
                    val format = MediaFormat.createVideoFormat(attempt.mime, attempt.encW, attempt.encH).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, attempt.bitrateBps)
                        setInteger(MediaFormat.KEY_FRAME_RATE, attempt.fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        if (attempt.useVbr) {
                            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                        }
                        if (attempt.useProfile && cfg.preferredProfile != null && cfg.preferredLevel != null) {
                            setInteger(MediaFormat.KEY_PROFILE, cfg.preferredProfile)
                            setInteger(MediaFormat.KEY_LEVEL, cfg.preferredLevel)
                        }
                    }
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    ConfiguredVideoResult(
                        codec = codec,
                        displayWidth = attempt.dispW,
                        displayHeight = attempt.dispH,
                        encoderWidth = attempt.encW,
                        encoderHeight = attempt.encH,
                        rotationDegrees = attempt.rotation,
                        fps = attempt.fps,
                        codecLabel = attempt.label
                    )
                } catch (e: Exception) {
                    runCatching { codec.release() }
                    throw e
                }
            }.onFailure { lastError = it }.getOrNull()

            if (created != null) return created
        }
        throw IllegalStateException("Video encoder configuration failed: ${lastError?.message}", lastError)
    }

    private data class EncoderAttempt(
        val codecName: String,
        val mime: String,
        val label: String,
        val dispW: Int,
        val dispH: Int,
        val encW: Int,
        val encH: Int,
        val rotation: Int,
        val fps: Int,
        val bitrateBps: Int,
        val useProfile: Boolean,
        val useVbr: Boolean
    )

    private fun setupAudioPipelineIfRequested() {
        if (audioSource == AudioSourceOption.MUTE) {
            expectsAudioTrack = false
            return
        }
        val capture = StudioAudioCapture(
            context = context,
            mediaProjection = mediaProjection,
            audioSource = audioSource,
            internalGain = internalGain,
            micGain = micGain
        )
        if (!capture.prepare()) {
            expectsAudioTrack = false
            return
        }
        val targetBitrate = if (audioQuality.isLosslessWav) 320_000 else audioQuality.bitrateBps
        val encoderPair = StudioAudioCapture.createAacEncoder(targetBitrate, capture.recommendedBufferSize)
        if (encoderPair == null) {
            capture.stopAndRelease()
            expectsAudioTrack = false
            return
        }
        audioCapture = capture
        audioEncoder = encoderPair.first
        expectsAudioTrack = true
    }

    private fun runVideoDrainLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var firstRawPtsUs = -1L
        var pausedOffsetUs = 0L
        var lastRawPtsUs = -1L
        var lastMuxedPtsUs = -1L

        var windowStartMs = SystemClock.elapsedRealtime()
        var windowFrames = 0
        var windowBytes = 0L

        while (true) {
            val outIdx = runCatching { codec.dequeueOutputBuffer(info, VIDEO_DEQUEUE_TIMEOUT_US) }.getOrDefault(-999)
            if (outIdx == -999) break

            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (videoTrackIndex < 0) {
                            videoTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            tryStartMuxerLocked()
                        }
                    }
                }
                outIdx >= 0 -> {
                    val buf = codec.getOutputBuffer(outIdx)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                    if (!isConfig && buf != null && info.size > 0) {
                        if (isPaused.get()) {
                            // Drop stray in-flight frames while paused
                        } else {
                            val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            if (awaitKeyFrameAfterResume.get()) {
                                if (isKey) {
                                    // Anchor resumed PTS cleanly right after last muxed frame
                                    if (firstRawPtsUs >= 0L && lastMuxedPtsUs >= 0L) {
                                        val frameStepUs = (1_000_000L / actualFps.coerceAtLeast(30))
                                        val desiredRelPts = lastMuxedPtsUs + frameStepUs
                                        pausedOffsetUs = (info.presentationTimeUs - firstRawPtsUs) - desiredRelPts
                                    }
                                    awaitKeyFrameAfterResume.set(false)
                                } else {
                                    codec.releaseOutputBuffer(outIdx, false)
                                    continue
                                }
                            }

                            if (firstRawPtsUs < 0L) firstRawPtsUs = info.presentationTimeUs
                            if (lastRawPtsUs >= 0L && info.presentationTimeUs < lastRawPtsUs) {
                                pausedOffsetUs -= (lastRawPtsUs - info.presentationTimeUs)
                            }
                            lastRawPtsUs = info.presentationTimeUs

                            val relPts = (info.presentationTimeUs - firstRawPtsUs - pausedOffsetUs)
                                .coerceAtLeast(if (lastMuxedPtsUs >= 0L) lastMuxedPtsUs + 1_000L else 0L)

                            val wrote = writeSampleIfMuxerReady(videoTrackIndex, buf, info, relPts)
                            if (wrote) {
                                lastMuxedPtsUs = relPts
                                maxVideoPtsUs = relPts
                                videoFramesMuxed++
                                bytesWritten.addAndGet(info.size.toLong())

                                windowFrames++
                                windowBytes += info.size.toLong()
                                val nowMs = SystemClock.elapsedRealtime()
                                val elapsedWinMs = nowMs - windowStartMs
                                if (elapsedWinMs >= 900L) {
                                    val fps = ((windowFrames * 1000.0) / elapsedWinMs).roundToInt().coerceIn(0, 240)
                                    val kbps = ((windowBytes * 8.0) / elapsedWinMs).roundToInt().coerceAtLeast(0)
                                    measuredFpsAtomic.set(fps)
                                    liveBitrateKbpsAtomic.set(kbps)
                                    windowStartMs = nowMs
                                    windowFrames = 0
                                    windowBytes = 0L
                                }
                            }
                        }
                    }

                    codec.releaseOutputBuffer(outIdx, false)
                    if (isEos) break
                }
                else -> {
                    if (!isRunning.get()) {
                        // Continue draining until EOS or thread join timeout
                    }
                }
            }
        }
    }

    private fun feedAudioEncoder(codec: MediaCodec, pcm: ByteArray, length: Int) {
        if (!isRunning.get() || isPaused.get() || awaitKeyFrameAfterResume.get()) return
        var offset = 0
        while (offset < length && isRunning.get()) {
            val inIdx = runCatching { codec.dequeueInputBuffer(AUDIO_DEQUEUE_TIMEOUT_US) }.getOrDefault(-1)
            if (inIdx < 0) break
            val inBuf = codec.getInputBuffer(inIdx) ?: break
            val chunk = minOf(inBuf.capacity(), length - offset)
            inBuf.clear()
            inBuf.put(pcm, offset, chunk)
            val ptsUs = (audioSamplesMuxed * 1_000_000L) / StudioAudioCapture.SAMPLE_RATE
            runCatching { codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0) }
            offset += chunk
        }
    }

    private fun signalAudioEos(codec: MediaCodec) {
        runCatching {
            val inIdx = codec.dequeueInputBuffer(50_000L)
            if (inIdx >= 0) {
                val ptsUs = (audioSamplesMuxed * 1_000_000L) / StudioAudioCapture.SAMPLE_RATE
                codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
    }

    private fun runAudioDrainLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = runCatching { codec.dequeueOutputBuffer(info, AUDIO_DEQUEUE_TIMEOUT_US) }.getOrDefault(-999)
            if (outIdx == -999) break
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex < 0) {
                            audioTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            tryStartMuxerLocked()
                        }
                    }
                }
                outIdx >= 0 -> {
                    val buf = codec.getOutputBuffer(outIdx)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (!isConfig && buf != null && info.size > 0 && !isPaused.get() && !awaitKeyFrameAfterResume.get()) {
                        val ptsUs = (audioSamplesMuxed * 1_000_000L) / StudioAudioCapture.SAMPLE_RATE
                        if (writeSampleIfMuxerReady(audioTrackIndex, buf, info, ptsUs)) {
                            audioSamplesMuxed += 1024L // Exact AAC-LC frame size (1024 samples @ 48 kHz)
                            bytesWritten.addAndGet(info.size.toLong())
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (isEos) break
                }
            }
        }
    }

    private fun tryStartMuxerLocked() {
        if (muxerStarted) return
        val videoReady = videoTrackIndex >= 0
        val audioReady = !expectsAudioTrack || audioTrackIndex >= 0
        if (videoReady && audioReady) {
            runCatching {
                mediaMuxer?.start()
                muxerStarted = true
            }.onFailure {
                Log.e(TAG, "Failed to start MediaMuxer", it)
                onError("Muxer failed to start")
            }
        }
    }

    private fun writeSampleIfMuxerReady(
        trackIdx: Int,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        ptsUs: Long
    ): Boolean {
        synchronized(muxerLock) {
            if (!muxerStarted || trackIdx < 0) return false
            val muxer = mediaMuxer ?: return false
            val copyInfo = MediaCodec.BufferInfo().apply {
                set(info.offset, info.size, ptsUs, info.flags)
            }
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            return runCatching {
                muxer.writeSampleData(trackIdx, buffer, copyInfo)
                true
            }.getOrDefault(false)
        }
    }
}
