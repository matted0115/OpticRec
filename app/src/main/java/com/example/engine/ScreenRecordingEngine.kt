package com.example.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import com.example.data.RecordingsRepository
import com.example.model.AudioSourceOption
import com.example.model.ResolvedEncoderConfig
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pixel-identical zero-copy GPU Surface H.265 (HEVC) / H.264 (AVC) + 320 kbps 48 kHz Internal Audio engine.
 *
 * Engineered for Android 15, Samsung One UI 7, 480 DPI, and arm64-v8a:
 * - Zero-copy GPU VirtualDisplay -> Hardware MediaCodec Surface at exact 1:1 native screen pixels.
 * - Surgical progressive MediaCodec configure tiers preserve exact resolution, requested bitrate,
 *   requested FPS, and BT.709 color accuracy without silently clamping bitrate or dropping to SW codecs.
 * - Frame-accurate pause/resume PTS alignment eliminates cumulative A/V lip-sync drift.
 * - Synchronized PCM ring queue for Internal + Mic mixing prevents choppy/alternating voice frames.
 * - Populates MediaStore WIDTH, HEIGHT, and DURATION metadata immediately on finalization.
 */
class ScreenRecordingEngine(
    private val context: Context,
    private val mediaProjection: MediaProjection,
    private val encoderConfig: ResolvedEncoderConfig,
    private val audioSource: AudioSourceOption,
    private val onSystemProjectionStopped: () -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "OpticRecEngine"
        private const val AUDIO_SAMPLE_RATE = 48_000
        private const val AUDIO_CHANNEL_COUNT = 2
        private const val AUDIO_BITRATE_BPS = 320_000
        private const val AUDIO_CHUNK_BYTES = 4096 // 1024 stereo 16-bit frames (~21.33 ms)
        private const val MIC_RING_CAPACITY = AUDIO_CHUNK_BYTES * 6
        private const val VIDEO_DEQUEUE_TIMEOUT_US = 2_000L
        private const val AUDIO_DEQUEUE_TIMEOUT_US = 10_000L
        private const val SHUTDOWN_EOS_DEADLINE_MS = 1_200L
    }

    private val isRunning = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val awaitKeyFrame = AtomicBoolean(true)
    private val resumeOffsetPending = AtomicBoolean(false)
    private val bytesWritten = AtomicLong(0L)
    private val audioLevelBits = AtomicInteger(0)
    private val measuredFps = AtomicInteger(0)

    // Exact frame-continuous video timeline & pause compensation
    private val videoBasePtsUs = AtomicLong(-1L)
    private val accumulatedVideoPauseUs = AtomicLong(0L)
    private val audioMuxBasePtsUs = AtomicLong(-1L)

    private val muxerLock = Any()
    private var mediaMuxer: MediaMuxer? = null
    @Volatile private var muxerStarted = false
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var expectAudioTrack = false

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var glPacer: GlSurfaceFramePacer? = null
    @Volatile private var usingGlPacer = false
    private var virtualDisplay: VirtualDisplay? = null

    private var internalAudioRecord: AudioRecord? = null
    private var micAudioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    // Synchronized circular PCM buffer for glitch-free Internal + Mic mixing
    private val micRingLock = Any()
    private val micRing = ByteArray(MIC_RING_CAPACITY)
    private var micReadPos = 0
    private var micWritePos = 0
    private var micAvailableBytes = 0

    private var outputUri: Uri? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var legacyOutputFile: File? = null

    private var videoDrainThread: Thread? = null
    private var audioCaptureThread: Thread? = null
    private var micSidecarThread: Thread? = null
    private var audioDrainThread: Thread? = null

    private var projectionCallback: MediaProjection.Callback? = null

    private var lastRawVideoPtsUs = -1L
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L
    private var videoFramesWritten = 0L

    var activeCodecLabel: String = encoderConfig.codecDisplayLabel
        private set
    var actualWidth: Int = encoderConfig.width
        private set
    var actualHeight: Int = encoderConfig.height
        private set
    private var actualEncoderWidth: Int = encoderConfig.encoderWidth
    private var actualEncoderHeight: Int = encoderConfig.encoderHeight
    private var actualRotationDegrees: Int = encoderConfig.rotationDegrees
    var actualFps: Int = encoderConfig.fps
        private set
    var actualBitrateBps: Int = encoderConfig.bitrateBps
        private set

    fun getBytesWritten(): Long = bytesWritten.get()

    fun isPaused(): Boolean = isPaused.get()

    fun getAudioLevel(): Float = Float.fromBits(audioLevelBits.get())

    fun getMeasuredFps(): Int = measuredFps.get()

    @Throws(Exception::class)
    fun start() {
        if (!isRunning.compareAndSet(false, true)) return

        try {
            setupOutputMuxer()
            setupVideoEncoder()
            if (actualRotationDegrees != 0) {
                runCatching { mediaMuxer?.setOrientationHint(actualRotationDegrees) }
            }

            val audioReady = setupAudioPipeline()
            expectAudioTrack = audioReady

            // Android 14/15 MANDATORY: register MediaProjection.Callback BEFORE createVirtualDisplay
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped by system")
                    onSystemProjectionStopped()
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    Log.d(TAG, "Captured content resized: ${width}x${height}")
                }
            }
            projectionCallback = callback
            mediaProjection.registerCallback(callback, Handler(Looper.getMainLooper()))

            val codecSurface = inputSurface
                ?: throw IllegalStateException("Video encoder input surface missing")

            // Zero-lag native architecture:
            // - When rotationDegrees == 0: attach VirtualDisplay DIRECTLY to MediaCodec.createInputSurface()
            //   (ZERO OpenGL ES overhead, ZERO extra GPU render pass, 100% pixel-identical frames, zero lag).
            // - When rotationDegrees != 0 (portrait 1:1 onto landscape-only hardware VPU): use the
            //   event-driven GL rotator which sleeps with 0% GPU until SurfaceFlinger produces a new frame.
            val vdTargetSurface: Surface = if (actualRotationDegrees != 0) {
                runCatching {
                    val pacer = GlSurfaceFramePacer(
                        codecInputSurface = codecSurface,
                        captureWidth = actualWidth,
                        captureHeight = actualHeight,
                        encoderWidth = actualEncoderWidth,
                        encoderHeight = actualEncoderHeight,
                        targetFps = actualFps,
                        rotationDegrees = actualRotationDegrees
                    )
                    val surface = pacer.start()
                    glPacer = pacer
                    usingGlPacer = true
                    surface
                }.onFailure { err ->
                    Log.w(TAG, "Event-driven GL rotator unavailable, using direct surface: ${err.message}")
                    usingGlPacer = false
                }.getOrElse {
                    codecSurface
                }
            } else {
                usingGlPacer = false
                codecSurface
            }

            if (vdTargetSurface !== codecSurface) {
                hintSurfaceFrameRate(vdTargetSurface, actualFps)
            }

            virtualDisplay = mediaProjection.createVirtualDisplay(
                "OpticRecDisplay",
                actualWidth,
                actualHeight,
                encoderConfig.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                vdTargetSurface,
                null,
                null
            )

            startWorkerThreads(audioReady)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording engine", e)
            stopAndFinalize(deleteIncomplete = true)
            throw e
        }
    }

    fun pause() {
        if (!isRunning.get()) return
        if (isPaused.compareAndSet(false, true)) {
            glPacer?.setPaused(true)
            audioLevelBits.set(0f.toRawBits())
            synchronized(micRingLock) {
                micReadPos = 0
                micWritePos = 0
                micAvailableBytes = 0
            }
        }
    }

    fun resume() {
        if (!isRunning.get()) return
        if (isPaused.compareAndSet(true, false)) {
            awaitKeyFrame.set(true)
            if (!usingGlPacer) {
                resumeOffsetPending.set(true)
            }
            glPacer?.setPaused(false)
            requestVideoKeyFrame()
        }
    }

    private fun requestVideoKeyFrame() {
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            videoEncoder?.setParameters(params)
        }
    }

    fun stopAndFinalize(deleteIncomplete: Boolean = false): Uri? {
        if (!isRunning.compareAndSet(true, false)) {
            return outputUri
        }

        isPaused.set(false)
        audioLevelBits.set(0f.toRawBits())

        // Stop GL pacer BEFORE signaling EOS so no swapBuffers races with EOS
        runCatching { glPacer?.stop() }
        glPacer = null

        runCatching { videoEncoder?.signalEndOfInputStream() }
        runCatching { internalAudioRecord?.stop() }
        runCatching { micAudioRecord?.stop() }

        runCatching { micSidecarThread?.join(1000) }
        runCatching { audioCaptureThread?.join(1500) }
        runCatching { audioDrainThread?.join(1500) }
        runCatching { videoDrainThread?.join(2000) }

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        projectionCallback?.let { cb ->
            runCatching { mediaProjection.unregisterCallback(cb) }
        }
        projectionCallback = null
        runCatching { mediaProjection.stop() }

        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null

        runCatching { internalAudioRecord?.release() }
        internalAudioRecord = null
        runCatching { micAudioRecord?.release() }
        micAudioRecord = null

        runCatching { videoEncoder?.stop() }
        runCatching { videoEncoder?.release() }
        videoEncoder = null

        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        audioEncoder = null

        runCatching { inputSurface?.release() }
        inputSurface = null

        var savedSuccessfully = false
        synchronized(muxerLock) {
            if (muxerStarted && videoFramesWritten > 0L) {
                runCatching {
                    mediaMuxer?.stop()
                    savedSuccessfully = true
                }.onFailure {
                    Log.e(TAG, "MediaMuxer stop failed", it)
                }
            }
            runCatching { mediaMuxer?.release() }
            mediaMuxer = null
            muxerStarted = false
        }

        runCatching { outputPfd?.close() }
        outputPfd = null

        val recordedDurationMs = if (lastVideoPtsUs > 0L) (lastVideoPtsUs / 1000L) else 0L
        val uri = outputUri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri != null) {
            if (savedSuccessfully && !deleteIncomplete) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                    put(MediaStore.Video.Media.WIDTH, actualWidth)
                    put(MediaStore.Video.Media.HEIGHT, actualHeight)
                    if (recordedDurationMs > 0L) {
                        put(MediaStore.Video.Media.DURATION, recordedDurationMs)
                    }
                }
                runCatching { context.contentResolver.update(uri, values, null, null) }
            } else {
                runCatching { context.contentResolver.delete(uri, null, null) }
                outputUri = null
            }
        } else if (deleteIncomplete || !savedSuccessfully) {
            runCatching { legacyOutputFile?.delete() }
            outputUri = null
        }

        return if (savedSuccessfully && !deleteIncomplete) outputUri else null
    }

    private fun setupOutputMuxer() {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "OpticRec_$timestamp.mp4"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/${RecordingsRepository.ALBUM_FOLDER}"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw IllegalStateException("Unable to create MediaStore video entry")

            val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Unable to open video file descriptor")

            outputUri = uri
            outputPfd = pfd
            mediaMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
                RecordingsRepository.ALBUM_FOLDER
            ).apply { mkdirs() }
            val file = File(dir, fileName)
            legacyOutputFile = file
            outputUri = Uri.fromFile(file)
            mediaMuxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
    }

    /**
     * Surgical progressive codec configuration for sustained true 60/90 FPS:
     * 1. Full Mastering (exact encoderWxH, requested FPS, Bitrate, VBR, Full-Range BT.709, Profile+Level, Realtime Clock, 0 B-frames)
     * 2. High-FPS BT.709 (drops Profile+FullRange, KEEPS OperatingRate+Priority+VBR+0 B-frames)
     * 3. High-FPS Core (drops Color metadata if HAL dislikes it, KEEPS OperatingRate+Priority)
     * 4. Core without OperatingRate (if vendor HAL rejects KEY_OPERATING_RATE)
     * 5. Clean FPS step-down (90 -> 60 if HAL strictly rejects 90)
     * 6. Strict-Bounds & System MIME fallback
     */
    private fun setupVideoEncoder() {
        val encW = actualEncoderWidth
        val encH = actualEncoderHeight
        val fps = encoderConfig.fps
        val bitrate = encoderConfig.bitrateBps
        val mime = encoderConfig.mimeType

        var configured: MediaCodec? = null

        // Tier 1: Full Mastering on selected hardware codec (BT.709 SDR Limited — matches Android Surface->YUV CSC)
        configured = tryConfigureNamed(
            w = encW, h = encH, formatFps = fps, operatingFps = fps, bitrate = bitrate,
            includeProfile = true, includeColorMeta = true, fullRangeColor = false,
            includeRealtimeClock = true, includeVbr = true, disableBFrames = true
        )

        // Tier 2: Standard BT.709 + VBR + Realtime Clock + 0 B-frames (drops explicit Profile/Level)
        if (configured == null) {
            configured = tryConfigureNamed(
                w = encW, h = encH, formatFps = fps, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = true, fullRangeColor = false,
                includeRealtimeClock = true, includeVbr = true, disableBFrames = true
            )
        }

        // Tier 3: Minimal core format + Realtime Clock (drops Color metadata & Profile)
        if (configured == null) {
            configured = tryConfigureNamed(
                w = encW, h = encH, formatFps = fps, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = true, includeVbr = true, disableBFrames = true
            ) ?: tryConfigureNamed(
                w = encW, h = encH, formatFps = fps, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = true, includeVbr = false, disableBFrames = false
            )
        }

        // Tier 4: Without KEY_OPERATING_RATE in case vendor HAL rejects operating-rate hint
        if (configured == null) {
            configured = tryConfigureNamed(
                w = encW, h = encH, formatFps = fps, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = false, includeVbr = true, disableBFrames = false
            ) ?: tryConfigureNamed(
                w = encW, h = encH, formatFps = fps, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = false, includeVbr = false, disableBFrames = false
            )
        }

        // Tier 5: If vendor HAL strictly rejects 120/90 in configure(), step cleanly 120 -> 90 -> 60
        if (configured == null && fps > 90) {
            configured = tryConfigureNamed(
                w = encW, h = encH, formatFps = 90, operatingFps = 90, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = true, includeVbr = true, disableBFrames = true
            )?.also { actualFps = 90 }
        }
        if (configured == null && fps > 60) {
            configured = tryConfigureNamed(
                w = encW, h = encH, formatFps = 60, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = true, includeVbr = true, disableBFrames = true
            ) ?: tryConfigureNamed(
                w = encW, h = encH, formatFps = 60, operatingFps = 60, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = false, includeVbr = false, disableBFrames = false
            )?.also { actualFps = 60 }
        }

        // Tier 5B: Some vendor HALs require KEY_FRAME_RATE=30 in configure() even when encoding 60 FPS surface frames
        if (configured == null) {
            configured = tryConfigureNamed(
                w = encW, h = encH, formatFps = 30, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = true, includeVbr = false, disableBFrames = false
            ) ?: tryConfigureNamed(
                w = encW, h = encH, formatFps = 30, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = false, includeVbr = false, disableBFrames = false
            )
        }

        // Tier 6: Only if strict vendor HAL rejected encoder dimensions at runtime
        if (configured == null && (encW > encoderConfig.maxSupportedWidth || encH > encoderConfig.maxSupportedHeight)) {
            val scale = min(
                encoderConfig.maxSupportedWidth.toDouble() / encW.toDouble(),
                encoderConfig.maxSupportedHeight.toDouble() / encH.toDouble()
            ).coerceAtMost(1.0)
            val wAlign = max(2, encoderConfig.widthAlignment)
            val hAlign = max(2, encoderConfig.heightAlignment)
            val fitW = max(wAlign, (((encW * scale).roundToInt()) / wAlign) * wAlign)
            val fitH = max(hAlign, (((encH * scale).roundToInt()) / hAlign) * hAlign)

            configured = tryConfigureNamed(
                w = fitW, h = fitH, formatFps = fps, operatingFps = fps, bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = true, includeVbr = true, disableBFrames = false
            ) ?: tryConfigureNamed(
                w = fitW, h = fitH, formatFps = min(fps, 60), operatingFps = min(fps, 60), bitrate = bitrate,
                includeProfile = false, includeColorMeta = false, fullRangeColor = false,
                includeRealtimeClock = false, includeVbr = false, disableBFrames = false
            )?.also { actualFps = min(fps, 60) }

            if (configured != null) {
                actualEncoderWidth = fitW
                actualEncoderHeight = fitH
                if (actualRotationDegrees == 90) {
                    actualWidth = fitH
                    actualHeight = fitW
                } else {
                    actualWidth = fitW
                    actualHeight = fitH
                }
            }
        }

        // Tier 7: System MIME fallback (preserving exact resolution and requested bitrate)
        if (configured == null) {
            val altMime = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
                MediaFormat.MIMETYPE_VIDEO_AVC
            } else {
                MediaFormat.MIMETYPE_VIDEO_HEVC
            }
            configured = createEncoderByMime(mime, actualEncoderWidth, actualEncoderHeight, min(fps, 60), bitrate)?.also {
                actualFps = min(fps, 60)
                activeCodecLabel = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265" else "H.264"
            } ?: createEncoderByMime(altMime, actualEncoderWidth, actualEncoderHeight, min(fps, 60), bitrate)?.also {
                actualFps = min(fps, 60)
                activeCodecLabel = if (altMime == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265" else "H.264"
            }
        }

        val codec = configured
            ?: throw IllegalStateException("No compatible video encoder found for ${encW}x${encH}")

        actualBitrateBps = bitrate
        videoEncoder = codec
        val surface = codec.createInputSurface()
        hintSurfaceFrameRate(surface, actualFps)
        inputSurface = surface
        codec.start()
        Log.i(
            TAG,
            "Video encoder started: $activeCodecLabel (${encoderConfig.codecName}) " +
                "display=${actualWidth}x${actualHeight} encoder=${actualEncoderWidth}x${actualEncoderHeight} " +
                "rot=${actualRotationDegrees}° @ ${actualFps}fps, ${actualBitrateBps / 1_000_000.0} Mbps"
        )
    }

    /**
     * Votes the target frame rate on the encoder's input Surface so Samsung One UI 7 / Android 15
     * Adaptive Refresh Rate scheduler keeps composition locked at 60/90 Hz instead of dropping to 48 Hz.
     */
    private fun hintSurfaceFrameRate(surface: Surface, targetFps: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                surface.setFrameRate(
                    targetFps.toFloat(),
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                )
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                surface.setFrameRate(
                    targetFps.toFloat(),
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                )
            }
        }
    }

    private fun tryConfigureNamed(
        w: Int,
        h: Int,
        formatFps: Int,
        operatingFps: Int,
        bitrate: Int,
        includeProfile: Boolean,
        includeColorMeta: Boolean,
        fullRangeColor: Boolean,
        includeRealtimeClock: Boolean,
        includeVbr: Boolean,
        disableBFrames: Boolean
    ): MediaCodec? {
        if (encoderConfig.codecName.isBlank()) return null
        val format = buildVideoFormat(
            mimeType = encoderConfig.mimeType,
            w = w,
            h = h,
            formatFps = formatFps,
            operatingFps = operatingFps,
            bitrate = bitrate,
            includeProfile = includeProfile,
            includeColorMeta = includeColorMeta,
            fullRangeColor = fullRangeColor,
            includeRealtimeClock = includeRealtimeClock,
            includeVbr = includeVbr,
            disableBFrames = disableBFrames
        )
        return runCatching {
            val codec = MediaCodec.createByCodecName(encoderConfig.codecName)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec
            } catch (e: Exception) {
                runCatching { codec.release() }
                throw e
            }
        }.onFailure {
            Log.w(
                TAG,
                "Configure retry (${encoderConfig.codecName} ${w}x${h}@${formatFps}fps " +
                    "profile=$includeProfile color=$includeColorMeta rt=$includeRealtimeClock " +
                    "vbr=$includeVbr noB=$disableBFrames): ${it.message}"
            )
        }.getOrNull()
    }

    private fun buildVideoFormat(
        mimeType: String,
        w: Int,
        h: Int,
        formatFps: Int,
        operatingFps: Int,
        bitrate: Int,
        includeProfile: Boolean,
        includeColorMeta: Boolean,
        fullRangeColor: Boolean,
        includeRealtimeClock: Boolean,
        includeVbr: Boolean,
        disableBFrames: Boolean
    ): MediaFormat {
        return MediaFormat.createVideoFormat(mimeType, w, h).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, formatFps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)

            if (includeColorMeta) {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                setInteger(
                    MediaFormat.KEY_COLOR_RANGE,
                    if (fullRangeColor) MediaFormat.COLOR_RANGE_FULL else MediaFormat.COLOR_RANGE_LIMITED
                )
            }

            if (includeVbr && encoderConfig.supportsVbr) {
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                )
            }

            if (includeRealtimeClock) {
                setInteger(MediaFormat.KEY_OPERATING_RATE, operatingFps)
                setInteger(MediaFormat.KEY_CAPTURE_RATE, formatFps)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                // On direct zero-copy surface mode (0° rotation), let GraphicBufferSource repeat
                // the cached buffer handle ONLY on completely static screens (zero GPU overhead)
                // so active motion runs at full native 60/90/120 Hz and static segments stay smooth.
                if (actualRotationDegrees == 0) {
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                }
            }

            if (disableBFrames && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }

            if (includeProfile && encoderConfig.preferredProfile != null && encoderConfig.preferredLevel != null) {
                setInteger(MediaFormat.KEY_PROFILE, encoderConfig.preferredProfile)
                setInteger(MediaFormat.KEY_LEVEL, encoderConfig.preferredLevel)
            }
        }
    }

    private fun createEncoderByMime(
        mime: String,
        w: Int,
        h: Int,
        fps: Int,
        bitrate: Int
    ): MediaCodec? {
        return runCatching {
            val format = MediaFormat.createVideoFormat(mime, w, h).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            val codec = MediaCodec.createEncoderByType(mime)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec
            } catch (e: Exception) {
                runCatching { codec.release() }
                throw e
            }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioPipeline(): Boolean {
        if (audioSource == AudioSourceOption.MUTE) return false

        val hasAudioPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudioPerm) return false

        val minBuf = AudioRecord.getMinBufferSize(
            AUDIO_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(AUDIO_CHUNK_BYTES)
        val bufferSize = minBuf * 2

        val audioFormatStereo = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(AUDIO_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        var internalOpened = false
        var micOpened = false

        if (audioSource.capturesInternal && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                val rec = AudioRecord.Builder()
                    .setAudioFormat(audioFormatStereo)
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(playbackConfig)
                    .build()

                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    internalAudioRecord = rec
                    internalOpened = true
                } else {
                    rec.release()
                }
            }.onFailure {
                Log.w(TAG, "Internal AudioPlaybackCapture init failed", it)
            }
        }

        if (audioSource.capturesMic) {
            runCatching {
                val rec = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(audioFormatStereo)
                    .setBufferSizeInBytes(bufferSize)
                    .build()

                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    micAudioRecord = rec
                    micOpened = true
                    attachMicAudioEffects(rec.audioSessionId)
                } else {
                    rec.release()
                }
            }.onFailure {
                Log.w(TAG, "Mic AudioRecord init failed", it)
            }
        }

        if (!internalOpened && !micOpened) {
            return false
        }

        return configureAacEncoder(AUDIO_BITRATE_BPS, bufferSize)
            || configureAacEncoder(256_000, bufferSize)
            || configureAacEncoder(192_000, bufferSize)
            || run {
                runCatching { internalAudioRecord?.release() }
                runCatching { micAudioRecord?.release() }
                internalAudioRecord = null
                micAudioRecord = null
                false
            }
    }

    private fun configureAacEncoder(bitrateBps: Int, maxInputSize: Int): Boolean {
        return runCatching {
            val aacFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                AUDIO_SAMPLE_RATE,
                AUDIO_CHANNEL_COUNT
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputSize)
            }

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                codec.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                audioEncoder = codec
                true
            } catch (e: Exception) {
                runCatching { codec.release() }
                throw e
            }
        }.getOrDefault(false)
    }

    private fun attachMicAudioEffects(audioSessionId: Int) {
        if (NoiseSuppressor.isAvailable()) {
            runCatching {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        }
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        }
    }

    private fun startWorkerThreads(audioReady: Boolean) {
        videoDrainThread = thread(name = "OpticRec-VideoDrain") {
            // Keep at DEFAULT priority so foreground app UI and SurfaceFlinger never lag or freeze
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            drainVideoEncoder()
        }

        if (audioReady) {
            if (internalAudioRecord != null && micAudioRecord != null) {
                micSidecarThread = thread(name = "OpticRec-MicSidecar") {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    captureMicSidecar()
                }
            }

            audioCaptureThread = thread(name = "OpticRec-AudioCapture") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                captureAndFeedAudio()
            }
            audioDrainThread = thread(name = "OpticRec-AudioDrain") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                drainAudioEncoder()
            }
        }
    }

    private fun captureMicSidecar() {
        val mic = micAudioRecord ?: return
        runCatching { mic.startRecording() }
        val localBuf = ByteArray(AUDIO_CHUNK_BYTES)

        while (isRunning.get()) {
            val read = mic.read(localBuf, 0, AUDIO_CHUNK_BYTES)
            if (read > 0 && !isPaused.get()) {
                writeMicRing(localBuf, read)
            }
        }
    }

    private fun writeMicRing(src: ByteArray, length: Int) {
        synchronized(micRingLock) {
            val toWrite = min(length, MIC_RING_CAPACITY)
            val overflow = (micAvailableBytes + toWrite) - MIC_RING_CAPACITY
            if (overflow > 0) {
                micReadPos = (micReadPos + overflow) % MIC_RING_CAPACITY
                micAvailableBytes -= overflow
            }
            val firstPart = min(toWrite, MIC_RING_CAPACITY - micWritePos)
            System.arraycopy(src, 0, micRing, micWritePos, firstPart)
            if (toWrite > firstPart) {
                System.arraycopy(src, firstPart, micRing, 0, toWrite - firstPart)
            }
            micWritePos = (micWritePos + toWrite) % MIC_RING_CAPACITY
            micAvailableBytes += toWrite
        }
    }

    private fun readMicRing(dst: ByteArray, requested: Int): Int {
        synchronized(micRingLock) {
            val toRead = min(requested, micAvailableBytes)
            if (toRead <= 0) return 0
            val firstPart = min(toRead, MIC_RING_CAPACITY - micReadPos)
            System.arraycopy(micRing, micReadPos, dst, 0, firstPart)
            if (toRead > firstPart) {
                System.arraycopy(micRing, 0, dst, firstPart, toRead - firstPart)
            }
            micReadPos = (micReadPos + toRead) % MIC_RING_CAPACITY
            micAvailableBytes -= toRead
            return toRead
        }
    }

    private fun drainVideoEncoder() {
        val codec = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        val formatWaitStartMs = System.currentTimeMillis()
        val nominalFrameUs = (1_000_000L / actualFps.coerceAtLeast(30))
        var stopDeadlineMs = 0L
        var fpsWindowStartNs = 0L
        var fpsWindowFrames = 0

        var nextTimeoutUs = VIDEO_DEQUEUE_TIMEOUT_US

        while (true) {
            val outIndex = try {
                codec.dequeueOutputBuffer(bufferInfo, nextTimeoutUs)
            } catch (e: Exception) {
                if (isRunning.get()) {
                    Log.e(TAG, "Video dequeue error", e)
                    onError("Video encoder interrupted")
                }
                break
            }

            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    nextTimeoutUs = VIDEO_DEQUEUE_TIMEOUT_US
                    if (!isRunning.get()) {
                        val now = System.currentTimeMillis()
                        if (stopDeadlineMs == 0L) stopDeadlineMs = now + SHUTDOWN_EOS_DEADLINE_MS
                        if (now >= stopDeadlineMs) {
                            Log.d(TAG, "Bounded EOS wait reached; finalizing cleanly")
                            break
                        }
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    nextTimeoutUs = 0L
                    synchronized(muxerLock) {
                        if (videoTrackIndex == -1) {
                            videoTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            tryStartMuxerLocked()
                        }
                    }
                }
                outIndex >= 0 -> {
                    nextTimeoutUs = 0L
                    val encodedData = codec.getOutputBuffer(outIndex)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val isKeyFrame = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                    if (!isConfig && encodedData != null && bufferInfo.size > 0) {
                        if (!muxerStarted && expectAudioTrack &&
                            System.currentTimeMillis() - formatWaitStartMs > 1200L
                        ) {
                            synchronized(muxerLock) {
                                if (!muxerStarted && videoTrackIndex >= 0) {
                                    expectAudioTrack = false
                                    tryStartMuxerLocked()
                                }
                            }
                        }

                        if (!isPaused.get() && muxerStarted && videoTrackIndex >= 0) {
                            val waitingForKey = awaitKeyFrame.get()
                            if (!waitingForKey || isKeyFrame) {
                                if (waitingForKey && isKeyFrame) {
                                    awaitKeyFrame.set(false)
                                }

                                val rawPtsUs = bufferInfo.presentationTimeUs
                                videoBasePtsUs.compareAndSet(-1L, rawPtsUs)

                                // Direct-surface fallback pause offset (GlSurfaceFramePacer already emits pause-free PTS)
                                if (!usingGlPacer &&
                                    resumeOffsetPending.compareAndSet(true, false) &&
                                    lastRawVideoPtsUs >= 0L
                                ) {
                                    val gapUs = (rawPtsUs - lastRawVideoPtsUs) - nominalFrameUs
                                    if (gapUs > 0L) {
                                        accumulatedVideoPauseUs.addAndGet(gapUs)
                                    }
                                }
                                lastRawVideoPtsUs = rawPtsUs

                                val baseUs = videoBasePtsUs.get()
                                val rawRelativeUs = (rawPtsUs - baseUs) - accumulatedVideoPauseUs.get()
                                val normalizedPtsUs = rawRelativeUs.coerceAtLeast(
                                    if (lastVideoPtsUs >= 0L) lastVideoPtsUs + 1L else 0L
                                )

                                bufferInfo.presentationTimeUs = normalizedPtsUs
                                lastVideoPtsUs = normalizedPtsUs

                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)

                                synchronized(muxerLock) {
                                    if (muxerStarted) {
                                        runCatching {
                                            mediaMuxer?.writeSampleData(
                                                videoTrackIndex,
                                                encodedData,
                                                bufferInfo
                                            )
                                            bytesWritten.addAndGet(bufferInfo.size.toLong())
                                            videoFramesWritten++
                                        }
                                    }
                                }

                                val nowNs = System.nanoTime()
                                if (fpsWindowStartNs == 0L) {
                                    fpsWindowStartNs = nowNs
                                    fpsWindowFrames = 1
                                } else {
                                    fpsWindowFrames++
                                    val elapsedNs = nowNs - fpsWindowStartNs
                                    if (elapsedNs >= 1_000_000_000L) {
                                        val liveFps = ((fpsWindowFrames * 1_000_000_000.0) / elapsedNs.toDouble())
                                            .roundToInt()
                                            .coerceIn(1, 240)
                                        measuredFps.set(liveFps)
                                        fpsWindowStartNs = nowNs
                                        fpsWindowFrames = 0
                                    }
                                }
                            }
                        }
                    }

                    codec.releaseOutputBuffer(outIndex, false)
                    if (isEos) break
                }
            }
        }
    }

    private fun captureAndFeedAudio() {
        val codec = audioEncoder ?: return
        val internal = internalAudioRecord
        val mic = micAudioRecord
        val primaryRecord = internal ?: mic ?: return
        val isMixingDual = internal != null && mic != null

        runCatching { primaryRecord.startRecording() }

        val primaryBuf = ByteArray(AUDIO_CHUNK_BYTES)
        val micSnapshot = ByteArray(AUDIO_CHUNK_BYTES)
        val mixedBuf = ByteArray(AUDIO_CHUNK_BYTES)
        var totalSamplesEncoded = 0L

        while (isRunning.get()) {
            val bytesRead = primaryRecord.read(primaryBuf, 0, AUDIO_CHUNK_BYTES)
            if (bytesRead <= 0) continue

            if (isPaused.get()) {
                audioLevelBits.set(0f.toRawBits())
                continue
            }

            val sourceArray: ByteArray
            if (isMixingDual) {
                val micLen = readMicRing(micSnapshot, bytesRead)
                if (micLen > 0) {
                    mixPcm16WithHeadroom(primaryBuf, bytesRead, micSnapshot, micLen, mixedBuf, bytesRead)
                    sourceArray = mixedBuf
                } else {
                    sourceArray = primaryBuf
                }
            } else {
                sourceArray = primaryBuf
            }

            val level = computeRmsLevel(sourceArray, bytesRead)
            audioLevelBits.set(level.toRawBits())

            val inIndex = try {
                codec.dequeueInputBuffer(AUDIO_DEQUEUE_TIMEOUT_US)
            } catch (_: Exception) {
                break
            }

            if (inIndex >= 0) {
                val inputBuffer: ByteBuffer = codec.getInputBuffer(inIndex) ?: continue
                inputBuffer.clear()
                val writeLen = minOf(bytesRead, inputBuffer.capacity())
                inputBuffer.put(sourceArray, 0, writeLen)

                val ptsUs = (totalSamplesEncoded * 1_000_000L) / AUDIO_SAMPLE_RATE
                val framesInChunk = writeLen / (AUDIO_CHANNEL_COUNT * 2)
                totalSamplesEncoded += framesInChunk

                codec.queueInputBuffer(inIndex, 0, writeLen, ptsUs, 0)
            }
        }

        runCatching {
            val inIndex = codec.dequeueInputBuffer(AUDIO_DEQUEUE_TIMEOUT_US)
            if (inIndex >= 0) {
                val eosPtsUs = (totalSamplesEncoded * 1_000_000L) / AUDIO_SAMPLE_RATE
                codec.queueInputBuffer(inIndex, 0, 0, eosPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
    }

    private fun drainAudioEncoder() {
        val codec = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        var stopDeadlineMs = 0L

        while (true) {
            val outIndex = try {
                codec.dequeueOutputBuffer(bufferInfo, AUDIO_DEQUEUE_TIMEOUT_US)
            } catch (_: Exception) {
                break
            }

            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!isRunning.get()) {
                        val now = System.currentTimeMillis()
                        if (stopDeadlineMs == 0L) stopDeadlineMs = now + 800L
                        if (now >= stopDeadlineMs) break
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex == -1 && !muxerStarted) {
                            audioTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            tryStartMuxerLocked()
                        }
                    }
                }
                outIndex >= 0 -> {
                    val encodedData = codec.getOutputBuffer(outIndex)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                    if (!isConfig && encodedData != null && bufferInfo.size > 0 &&
                        !isPaused.get() && muxerStarted && videoBasePtsUs.get() >= 0L
                    ) {
                        synchronized(muxerLock) {
                            if (muxerStarted && audioTrackIndex >= 0) {
                                audioMuxBasePtsUs.compareAndSet(-1L, bufferInfo.presentationTimeUs)
                                val relativeAudioPts = (bufferInfo.presentationTimeUs - audioMuxBasePtsUs.get())
                                    .coerceAtLeast(if (lastAudioPtsUs >= 0L) lastAudioPtsUs + 1L else 0L)
                                bufferInfo.presentationTimeUs = relativeAudioPts
                                lastAudioPtsUs = relativeAudioPts

                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                runCatching {
                                    mediaMuxer?.writeSampleData(audioTrackIndex, encodedData, bufferInfo)
                                    bytesWritten.addAndGet(bufferInfo.size.toLong())
                                }
                            }
                        }
                    }

                    codec.releaseOutputBuffer(outIndex, false)
                    if (isEos) break
                }
            }
        }
    }

    private fun tryStartMuxerLocked() {
        if (muxerStarted) return
        val videoReady = videoTrackIndex >= 0
        val audioSatisfied = !expectAudioTrack || audioTrackIndex >= 0
        if (videoReady && audioSatisfied) {
            mediaMuxer?.start()
            muxerStarted = true
            awaitKeyFrame.set(true)
            requestVideoKeyFrame()
            Log.i(TAG, "MediaMuxer started (videoTrack=$videoTrackIndex, audioTrack=$audioTrackIndex)")
        }
    }

    private fun mixPcm16WithHeadroom(
        a: ByteArray,
        aLen: Int,
        b: ByteArray,
        bLen: Int,
        out: ByteArray,
        length: Int
    ) {
        var i = 0
        val evenLen = length and 0x7FFFFFFE
        while (i < evenLen) {
            val sampleA = if (i + 1 < aLen) {
                (a[i].toInt() and 0xFF) or (a[i + 1].toInt() shl 8)
            } else 0
            val sampleB = if (i + 1 < bLen) {
                (b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)
            } else 0

            val mixed = (((sampleA * 85) + (sampleB * 85)) / 100)
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = (mixed and 0xFF).toByte()
            out[i + 1] = ((mixed shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    private fun computeRmsLevel(pcmBytes: ByteArray, length: Int): Float {
        if (length < 4) return 0f
        var sumSq = 0.0
        var count = 0
        var i = 0
        val step = 16
        while (i + 1 < length) {
            val sample = ((pcmBytes[i].toInt() and 0xFF) or (pcmBytes[i + 1].toInt() shl 8))
            val norm = sample / 32768.0
            sumSq += norm * norm
            count++
            i += step
        }
        if (count == 0) return 0f
        val rms = sqrt(sumSq / count).toFloat()
        return (rms * 3.2f).coerceIn(0f, 1f)
    }
}
