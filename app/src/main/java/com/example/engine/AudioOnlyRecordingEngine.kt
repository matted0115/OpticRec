package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import com.example.data.RecordingsRepository
import com.example.model.AudioQualityOption
import com.example.model.AudioSourceOption
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.max

/**
 * Pure Studio Audio-Only Recorder (NO video track, NO VirtualDisplay, 0% GPU).
 *
 * Supports two mastering formats via [StudioAudioCapture]:
 * 1. AAC-LC Stereo M4A (`audio/mp4`, 192 / 256 / 320 kbps @ 48 kHz)
 * 2. Uncompressed Lossless PCM WAV (`audio/wav`, 1536 kbps 16-bit 48 kHz Stereo)
 */
class AudioOnlyRecordingEngine(
    private val context: Context,
    private val mediaProjection: MediaProjection?,
    private val audioSource: AudioSourceOption,
    private val audioQuality: AudioQualityOption = AudioQualityOption.AAC_320,
    private val internalGain: Float = 1.0f,
    private val micGain: Float = 1.0f,
    private val onSystemProjectionStopped: () -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "OpticRecAudioStudio"
        private const val DEQUEUE_TIMEOUT_US = 8_000L
        private const val SHUTDOWN_EOS_DEADLINE_MS = 1_200L
    }

    private val isRunning = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val bytesWritten = AtomicLong(0L)
    private val pcmDataBytesWritten = AtomicLong(0L)

    private val muxerLock = Any()
    private var mediaMuxer: MediaMuxer? = null
    @Volatile private var muxerStarted = false
    private var audioTrackIndex = -1
    @Volatile private var aacSamplesMuxed = 0L

    private var audioCapture: StudioAudioCapture? = null
    private var audioEncoder: MediaCodec? = null
    private var wavStream: FileOutputStream? = null

    private var outputUri: Uri? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null
    private var projectionCallback: MediaProjection.Callback? = null

    var activeBitrateBps: Int = audioQuality.bitrateBps
        private set

    val activeFormatLabel: String
        get() = if (audioQuality.isLosslessWav) "WAV · Lossless" else "M4A · ${activeBitrateBps / 1000}k"

    fun isPaused(): Boolean = isPaused.get()
    fun getBytesWritten(): Long = bytesWritten.get()
    fun getAudioLevelLeft(): Float = if (isPaused.get()) 0f else (audioCapture?.getLevelLeft() ?: 0f)
    fun getAudioLevelRight(): Float = if (isPaused.get()) 0f else (audioCapture?.getLevelRight() ?: 0f)
    fun getAudioLevel(): Float = max(getAudioLevelLeft(), getAudioLevelRight())

    fun start() {
        check(isRunning.compareAndSet(false, true)) { "AudioOnlyRecordingEngine already started" }
        try {
            registerProjectionCallbackIfNeeded()

            val capture = StudioAudioCapture(
                context = context,
                mediaProjection = mediaProjection,
                audioSource = audioSource,
                internalGain = internalGain,
                micGain = micGain
            )
            if (!capture.prepare()) {
                throw IllegalStateException("Unable to initialize audio capture hardware")
            }
            audioCapture = capture

            if (audioQuality.isLosslessWav) {
                prepareWavOutput()
                activeBitrateBps = AudioQualityOption.PCM_WAV.bitrateBps
                capture.start(
                    onPcmChunk = { pcm, len -> writeWavPcm(pcm, len) },
                    onFinished = { /* WAV finalizes in stopAndFinalize */ }
                )
            } else {
                prepareM4aOutput()
                val encoderPair = StudioAudioCapture.createAacEncoder(
                    requestedBitrateBps = audioQuality.bitrateBps,
                    maxInputSize = capture.recommendedBufferSize
                ) ?: throw IllegalStateException("Unable to initialize AAC-LC encoder")
                audioEncoder = encoderPair.first
                activeBitrateBps = encoderPair.second

                drainThread = thread(name = "OpticRec-AudioOnlyDrain") {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    runAacDrainLoop(encoderPair.first)
                }
                capture.start(
                    onPcmChunk = { pcm, len -> feedAacEncoder(encoderPair.first, pcm, len) },
                    onFinished = { signalAacEos(encoderPair.first) }
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "AudioOnlyRecordingEngine start failed", e)
            stopAndFinalize(deleteIncomplete = true)
            throw e
        }
    }

    fun pause() {
        if (!isRunning.get() || !isPaused.compareAndSet(false, true)) return
        audioCapture?.setPaused(true)
    }

    fun resume() {
        if (!isRunning.get() || !isPaused.compareAndSet(true, false)) return
        audioCapture?.setPaused(false)
    }

    fun stopAndFinalize(deleteIncomplete: Boolean): Uri? {
        isRunning.set(false)
        isPaused.set(false)

        runCatching { audioCapture?.stopAndRelease() }
        audioCapture = null

        var cleanStop = false
        var durationMs = 0L

        if (audioQuality.isLosslessWav) {
            val totalPcm = pcmDataBytesWritten.get()
            runCatching { wavStream?.flush() }
            runCatching { wavStream?.close() }
            wavStream = null

            runCatching { outputPfd?.close() }
            outputPfd = null

            val uri = outputUri
            if (!deleteIncomplete && totalPcm > 0L && uri != null) {
                val patched = runCatching {
                    context.contentResolver.openFileDescriptor(uri, "rw")?.use { rwPfd ->
                        FileOutputStream(rwPfd.fileDescriptor).channel.use { ch ->
                            ch.position(0L)
                            ch.write(ByteBuffer.wrap(StudioAudioCapture.buildWavHeader(totalPcm)))
                        }
                    }
                    true
                }.getOrDefault(false)
                cleanStop = patched
                durationMs = (totalPcm * 1000L) / (StudioAudioCapture.SAMPLE_RATE.toLong() * StudioAudioCapture.BYTES_PER_FRAME)
            }
        } else {
            runCatching { drainThread?.join(SHUTDOWN_EOS_DEADLINE_MS) }
            drainThread = null

            runCatching { audioEncoder?.stop() }
            runCatching { audioEncoder?.release() }
            audioEncoder = null

            synchronized(muxerLock) {
                if (muxerStarted) {
                    runCatching {
                        mediaMuxer?.stop()
                        cleanStop = true
                    }.onFailure { Log.w(TAG, "M4A muxer stop failed", it) }
                }
                runCatching { mediaMuxer?.release() }
                mediaMuxer = null
                muxerStarted = false
            }

            runCatching { outputPfd?.close() }
            outputPfd = null
            durationMs = (aacSamplesMuxed * 1000L) / StudioAudioCapture.SAMPLE_RATE
        }

        projectionCallback?.let { cb -> runCatching { mediaProjection?.unregisterCallback(cb) } }
        projectionCallback = null
        runCatching { mediaProjection?.stop() }

        val uri = outputUri
        outputUri = null

        val valid = !deleteIncomplete && cleanStop && bytesWritten.get() > 44L && uri != null
        if (valid) {
            val finalizeValues = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
                if (durationMs > 0L) put(MediaStore.Audio.Media.DURATION, durationMs)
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

    private fun registerProjectionCallbackIfNeeded() {
        val projection = mediaProjection ?: return
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                if (isRunning.get()) onSystemProjectionStopped()
            }
        }
        projectionCallback = cb
        projection.registerCallback(cb, Handler(Looper.getMainLooper()))
    }

    private fun prepareM4aOutput() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val title = "OpticRec_Audio_$stamp"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$title.m4a")
            put(MediaStore.Audio.Media.TITLE, title)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(
                MediaStore.Audio.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MUSIC}/${RecordingsRepository.ALBUM_FOLDER}"
            )
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Failed to create M4A MediaStore entry")
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IllegalStateException("Failed to open M4A file descriptor")
        outputUri = uri
        outputPfd = pfd
        mediaMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    private fun prepareWavOutput() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val title = "OpticRec_Master_$stamp"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$title.wav")
            put(MediaStore.Audio.Media.TITLE, title)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
            put(
                MediaStore.Audio.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MUSIC}/${RecordingsRepository.ALBUM_FOLDER}"
            )
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Failed to create WAV MediaStore entry")
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IllegalStateException("Failed to open WAV file descriptor")
        outputUri = uri
        outputPfd = pfd
        val fos = FileOutputStream(pfd.fileDescriptor)
        val placeholderHeader = StudioAudioCapture.buildWavHeader(0L)
        fos.write(placeholderHeader)
        bytesWritten.set(placeholderHeader.size.toLong())
        wavStream = fos
    }

    private fun writeWavPcm(pcm: ByteArray, length: Int) {
        if (!isRunning.get() || isPaused.get() || length <= 0) return
        val stream = wavStream ?: return
        runCatching {
            stream.write(pcm, 0, length)
            pcmDataBytesWritten.addAndGet(length.toLong())
            bytesWritten.addAndGet(length.toLong())
        }.onFailure { err ->
            Log.e(TAG, "WAV write error", err)
            onError("Audio write error: ${err.localizedMessage}")
        }
    }

    private fun feedAacEncoder(codec: MediaCodec, pcm: ByteArray, length: Int) {
        if (!isRunning.get() || isPaused.get()) return
        var offset = 0
        while (offset < length && isRunning.get()) {
            val inIdx = runCatching { codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US) }.getOrDefault(-1)
            if (inIdx < 0) break
            val inBuf = codec.getInputBuffer(inIdx) ?: break
            val chunk = minOf(inBuf.capacity(), length - offset)
            inBuf.clear()
            inBuf.put(pcm, offset, chunk)
            val ptsUs = (aacSamplesMuxed * 1_000_000L) / StudioAudioCapture.SAMPLE_RATE
            runCatching { codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0) }
            offset += chunk
        }
    }

    private fun signalAacEos(codec: MediaCodec) {
        runCatching {
            val inIdx = codec.dequeueInputBuffer(50_000L)
            if (inIdx >= 0) {
                val ptsUs = (aacSamplesMuxed * 1_000_000L) / StudioAudioCapture.SAMPLE_RATE
                codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
    }

    private fun runAacDrainLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = runCatching { codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US) }.getOrDefault(-999)
            if (outIdx == -999) break
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex < 0) {
                            audioTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            if (audioTrackIndex >= 0 && !muxerStarted) {
                                runCatching {
                                    mediaMuxer?.start()
                                    muxerStarted = true
                                }
                            }
                        }
                    }
                }
                outIdx >= 0 -> {
                    val buf = codec.getOutputBuffer(outIdx)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (!isConfig && buf != null && info.size > 0 && !isPaused.get()) {
                        synchronized(muxerLock) {
                            if (muxerStarted && audioTrackIndex >= 0) {
                                val ptsUs = (aacSamplesMuxed * 1_000_000L) / StudioAudioCapture.SAMPLE_RATE
                                val copyInfo = MediaCodec.BufferInfo().apply {
                                    set(info.offset, info.size, ptsUs, info.flags)
                                }
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                runCatching {
                                    mediaMuxer?.writeSampleData(audioTrackIndex, buf, copyInfo)
                                    aacSamplesMuxed += 1024L
                                    bytesWritten.addAndGet(info.size.toLong())
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (isEos) break
                }
            }
        }
    }
}
