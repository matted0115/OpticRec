package com.example.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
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
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.RecordingsRepository
import com.example.model.AudioSourceOption
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure studio-grade Internal / Mic Audio-Only recorder (NO video track, NO VirtualDisplay, 0% GPU).
 *
 * Captures 48 kHz 16-bit Stereo PCM via Android AudioPlaybackCapture (internal system audio)
 * and/or hardware Microphone, encodes to 320 kbps AAC-LC, and writes a universal M4A (`audio/mp4`)
 * file directly to Music/OpticRec with seamless pause/resume continuity.
 */
class AudioOnlyRecordingEngine(
    private val context: Context,
    private val mediaProjection: MediaProjection?,
    private val audioSource: AudioSourceOption,
    private val onSystemProjectionStopped: () -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "OpticRecAudioEngine"
        private const val SAMPLE_RATE = 48_000
        private const val CHANNEL_COUNT = 2
        private const val TARGET_BITRATE_BPS = 320_000
        private const val AUDIO_CHUNK_BYTES = 4096 // 1024 stereo 16-bit frames (~21.33 ms)
        private const val MIC_RING_CAPACITY = AUDIO_CHUNK_BYTES * 6
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val SHUTDOWN_EOS_DEADLINE_MS = 1_200L
    }

    private val isRunning = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val bytesWritten = AtomicLong(0L)
    private val audioLevelBits = AtomicInteger(0)

    private val muxerLock = Any()
    private var mediaMuxer: MediaMuxer? = null
    @Volatile private var muxerStarted = false
    private var audioTrackIndex = -1

    private var audioEncoder: MediaCodec? = null
    private var internalAudioRecord: AudioRecord? = null
    private var micAudioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    private val micRingLock = Any()
    private val micRing = ByteArray(MIC_RING_CAPACITY)
    private var micReadPos = 0
    private var micWritePos = 0
    private var micAvailableBytes = 0

    private var outputUri: Uri? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var legacyOutputFile: File? = null

    private var audioCaptureThread: Thread? = null
    private var micSidecarThread: Thread? = null
    private var audioDrainThread: Thread? = null
    private var projectionCallback: MediaProjection.Callback? = null

    private var lastAudioPtsUs = -1L
    private var audioFramesWritten = 0L

    var activeBitrateBps: Int = TARGET_BITRATE_BPS
        private set

    fun getBytesWritten(): Long = bytesWritten.get()

    fun isPaused(): Boolean = isPaused.get()

    fun getAudioLevel(): Float = Float.fromBits(audioLevelBits.get())

    @Throws(Exception::class)
    fun start() {
        if (!isRunning.compareAndSet(false, true)) return

        try {
            // Android 15 MANDATORY: register MediaProjection.Callback BEFORE AudioPlaybackCaptureConfiguration
            if (mediaProjection != null) {
                val cb = object : MediaProjection.Callback() {
                    override fun onStop() {
                        Log.i(TAG, "Audio capture MediaProjection stopped by system")
                        onSystemProjectionStopped()
                    }
                }
                projectionCallback = cb
                mediaProjection.registerCallback(cb, Handler(Looper.getMainLooper()))
            }

            setupOutputMuxer()
            val ready = setupAudioPipeline()
            if (!ready) {
                throw IllegalStateException("Unable to initialize internal or microphone audio capture")
            }

            startWorkerThreads()
            Log.i(TAG, "Audio-only M4A engine started: ${audioSource.label} @ ${activeBitrateBps / 1000} kbps")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio-only engine", e)
            stopAndFinalize(deleteIncomplete = true)
            throw e
        }
    }

    fun pause() {
        if (!isRunning.get()) return
        if (isPaused.compareAndSet(false, true)) {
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
        isPaused.compareAndSet(true, false)
    }

    fun stopAndFinalize(deleteIncomplete: Boolean = false): Uri? {
        if (!isRunning.compareAndSet(true, false)) {
            return outputUri
        }

        isPaused.set(false)
        audioLevelBits.set(0f.toRawBits())

        runCatching { internalAudioRecord?.stop() }
        runCatching { micAudioRecord?.stop() }

        runCatching { micSidecarThread?.join(1000) }
        runCatching { audioCaptureThread?.join(1500) }
        runCatching { audioDrainThread?.join(1500) }

        projectionCallback?.let { cb ->
            runCatching { mediaProjection?.unregisterCallback(cb) }
        }
        projectionCallback = null
        runCatching { mediaProjection?.stop() }

        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null

        runCatching { internalAudioRecord?.release() }
        internalAudioRecord = null
        runCatching { micAudioRecord?.release() }
        micAudioRecord = null

        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        audioEncoder = null

        var savedSuccessfully = false
        synchronized(muxerLock) {
            if (muxerStarted && audioFramesWritten > 0L) {
                runCatching {
                    mediaMuxer?.stop()
                    savedSuccessfully = true
                }.onFailure {
                    Log.e(TAG, "Audio MediaMuxer stop failed", it)
                }
            }
            runCatching { mediaMuxer?.release() }
            mediaMuxer = null
            muxerStarted = false
        }

        runCatching { outputPfd?.close() }
        outputPfd = null

        val recordedDurationMs = if (lastAudioPtsUs > 0L) (lastAudioPtsUs / 1000L) else 0L
        val uri = outputUri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri != null) {
            if (savedSuccessfully && !deleteIncomplete) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                    if (recordedDurationMs > 0L) {
                        put(MediaStore.Audio.Media.DURATION, recordedDurationMs)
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
        val baseTitle = "OpticRec_Audio_$timestamp"
        val fileName = "$baseTitle.m4a"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.TITLE, baseTitle)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MUSIC}/${RecordingsRepository.ALBUM_FOLDER}"
                )
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw IllegalStateException("Unable to create MediaStore audio entry")

            val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Unable to open audio file descriptor")

            outputUri = uri
            outputPfd = pfd
            mediaMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
                RecordingsRepository.ALBUM_FOLDER
            ).apply { mkdirs() }
            val file = File(dir, fileName)
            legacyOutputFile = file
            outputUri = Uri.fromFile(file)
            mediaMuxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioPipeline(): Boolean {
        val hasAudioPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudioPerm) return false

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(AUDIO_CHUNK_BYTES)
        val bufferSize = minBuf * 2

        val audioFormatStereo = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        var internalOpened = false
        var micOpened = false

        val projection = mediaProjection
        if (audioSource.capturesInternal &&
            projection != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        ) {
            runCatching {
                val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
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

        return configureAacEncoder(TARGET_BITRATE_BPS, bufferSize)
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
                SAMPLE_RATE,
                CHANNEL_COUNT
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
                activeBitrateBps = bitrateBps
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

    private fun startWorkerThreads() {
        if (internalAudioRecord != null && micAudioRecord != null) {
            micSidecarThread = thread(name = "OpticRec-AudioOnlyMic") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                captureMicSidecar()
            }
        }

        audioCaptureThread = thread(name = "OpticRec-AudioOnlyCapture") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            captureAndFeedAudio()
        }

        audioDrainThread = thread(name = "OpticRec-AudioOnlyDrain") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            drainAudioEncoder()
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

    private fun captureAndFeedAudio() {
        val codec = audioEncoder ?: return
        val primaryRecord = internalAudioRecord ?: micAudioRecord ?: return
        val mixWithMic = internalAudioRecord != null && micAudioRecord != null

        runCatching { primaryRecord.startRecording() }

        val primaryBuf = ByteArray(AUDIO_CHUNK_BYTES)
        val micMixBuf = ByteArray(AUDIO_CHUNK_BYTES)
        var totalSamplesFed = 0L

        while (isRunning.get()) {
            val bytesRead = primaryRecord.read(primaryBuf, 0, AUDIO_CHUNK_BYTES)
            if (bytesRead <= 0) continue

            if (isPaused.get()) {
                audioLevelBits.set(0f.toRawBits())
                continue
            }

            if (mixWithMic) {
                val micRead = readMicRing(micMixBuf, bytesRead)
                if (micRead > 0) {
                    mixPcm16InPlace(primaryBuf, micMixBuf, min(bytesRead, micRead))
                }
            }

            audioLevelBits.set(computeRmsLevel(primaryBuf, bytesRead).toRawBits())

            val inputIndex = runCatching { codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US) }.getOrDefault(-1)
            if (inputIndex >= 0) {
                val inputBuffer: ByteBuffer? = codec.getInputBuffer(inputIndex)
                if (inputBuffer != null) {
                    inputBuffer.clear()
                    val toPut = min(bytesRead, inputBuffer.remaining())
                    inputBuffer.put(primaryBuf, 0, toPut)

                    val ptsUs = (totalSamplesFed * 1_000_000L) / SAMPLE_RATE
                    val framesInChunk = toPut / (CHANNEL_COUNT * 2)
                    totalSamplesFed += framesInChunk

                    runCatching {
                        codec.queueInputBuffer(inputIndex, 0, toPut, ptsUs, 0)
                    }
                }
            }
        }

        val eosIndex = runCatching { codec.dequeueInputBuffer(25_000L) }.getOrDefault(-1)
        if (eosIndex >= 0) {
            val eosPtsUs = (totalSamplesFed * 1_000_000L) / SAMPLE_RATE
            runCatching {
                codec.queueInputBuffer(eosIndex, 0, 0, eosPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
    }

    private fun drainAudioEncoder() {
        val codec = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        var stopDeadlineMs = 0L

        while (true) {
            val outIndex = try {
                codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
            } catch (e: Exception) {
                if (isRunning.get()) {
                    Log.e(TAG, "Audio-only dequeue error", e)
                    onError("Audio encoder interrupted")
                }
                break
            }

            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!isRunning.get()) {
                        val now = System.currentTimeMillis()
                        if (stopDeadlineMs == 0L) stopDeadlineMs = now + SHUTDOWN_EOS_DEADLINE_MS
                        if (now >= stopDeadlineMs) break
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex == -1) {
                            audioTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            if (audioTrackIndex >= 0 && !muxerStarted) {
                                mediaMuxer?.start()
                                muxerStarted = true
                            }
                        }
                    }
                }
                outIndex >= 0 -> {
                    val encodedData = codec.getOutputBuffer(outIndex)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                    if (!isConfig && encodedData != null && bufferInfo.size > 0 && muxerStarted && audioTrackIndex >= 0) {
                        val ptsUs = bufferInfo.presentationTimeUs.coerceAtLeast(
                            if (lastAudioPtsUs >= 0L) lastAudioPtsUs + 1L else 0L
                        )
                        bufferInfo.presentationTimeUs = ptsUs
                        lastAudioPtsUs = ptsUs

                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)

                        synchronized(muxerLock) {
                            if (muxerStarted) {
                                runCatching {
                                    mediaMuxer?.writeSampleData(audioTrackIndex, encodedData, bufferInfo)
                                    bytesWritten.addAndGet(bufferInfo.size.toLong())
                                    audioFramesWritten++
                                }
                            }
                        }
                    }

                    runCatching { codec.releaseOutputBuffer(outIndex, false) }
                    if (isEos) break
                }
            }
        }
    }

    private fun mixPcm16InPlace(primary: ByteArray, secondary: ByteArray, length: Int) {
        var i = 0
        while (i + 1 < length) {
            val s1 = ((primary[i + 1].toInt() shl 8) or (primary[i].toInt() and 0xFF)).toShort().toInt()
            val s2 = ((secondary[i + 1].toInt() shl 8) or (secondary[i].toInt() and 0xFF)).toShort().toInt()
            val mixed = ((s1 * 0.78f) + (s2 * 0.78f)).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            primary[i] = (mixed and 0xFF).toByte()
            primary[i + 1] = ((mixed shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    private fun computeRmsLevel(pcmBytes: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        var sumSq = 0.0
        var count = 0
        var i = 0
        while (i + 1 < length) {
            val sample = ((pcmBytes[i + 1].toInt() shl 8) or (pcmBytes[i].toInt() and 0xFF)).toShort().toDouble()
            val norm = sample / 32768.0
            sumSq += norm * norm
            count++
            i += 4 // Sample every other channel for fast lightweight metering
        }
        if (count == 0) return 0f
        val rms = sqrt(sumSq / count)
        return (rms * 3.2).toFloat().coerceIn(0f, 1f)
    }
}
