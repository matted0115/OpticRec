package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.data.RecordingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * Hardware-speed, zero-re-encoding Clip Studio Processor for OpticRec:
 * 1. Lossless MP4 Video Trimmer (keyframe-aligned MediaExtractor -> MediaMuxer stream copy).
 * 2. 1-Tap Lossless Audio Stem Extractor (demuxes AAC track from MP4 into Music/OpticRec as .m4a).
 */
object ClipStudioProcessor {

    private const val TAG = "OpticRecClipProcessor"
    private const val COPY_BUFFER_BYTES = 1024 * 1024 // 1 MB stream copy buffer

    /**
     * Trims a recorded MP4 clip losslessly between [startMs] and [endMs] with zero quality loss.
     */
    suspend fun trimVideoLossless(
        context: Context,
        sourceUri: Uri,
        sourceDisplayName: String,
        startMs: Long,
        endMs: Long
    ): Result<Uri> = withContext(Dispatchers.IO) {
        if (endMs <= startMs + 250L) {
            return@withContext Result.failure(IllegalArgumentException("Trim range must be at least 0.3s"))
        }

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var outputUri: Uri? = null
        var saved = false

        try {
            extractor.setDataSource(context, sourceUri, null)

            val rotationDegrees = readVideoRotation(context, sourceUri)
            val baseName = sourceDisplayName
                .removeSuffix(".mp4").removeSuffix(".MP4")
                .ifBlank { "OpticRec_Clip" }
            val outName = "${baseName}_Trim_${System.currentTimeMillis() % 10_000}.mp4"

            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, outName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/${RecordingsRepository.ALBUM_FOLDER}"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to allocate output file")
            outputUri = uri

            val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Unable to open output descriptor")

            pfd.use { descriptor ->
                val activeMuxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = activeMuxer
                if (rotationDegrees != 0) {
                    runCatching { activeMuxer.setOrientationHint(rotationDegrees) }
                }

                val trackMap = mutableMapOf<Int, Int>()
                var videoTrackIdx = -1
                var maxInputSize = COPY_BUFFER_BYTES

                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                        extractor.selectTrack(i)
                        val muxIdx = activeMuxer.addTrack(format)
                        trackMap[i] = muxIdx
                        if (mime.startsWith("video/") && videoTrackIdx == -1) {
                            videoTrackIdx = i
                        }
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        }
                    }
                }

                if (trackMap.isEmpty()) {
                    throw IllegalStateException("No playable tracks found in clip")
                }

                activeMuxer.start()

                val startUs = startMs * 1000L
                val endUs = endMs * 1000L
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                val buffer = ByteBuffer.allocateDirect(maxInputSize.coerceAtMost(4 * 1024 * 1024))
                val info = MediaCodec.BufferInfo()
                var basePtsUs = -1L
                var maxWrittenPtsUs = 0L
                var videoWritten = false
                val lastTrackPts = mutableMapOf<Int, Long>()

                while (true) {
                    val sampleTrack = extractor.sampleTrackIndex
                    if (sampleTrack < 0) break

                    val sampleTimeUs = extractor.sampleTime
                    if (sampleTimeUs < 0L) break

                    if (sampleTimeUs > endUs) {
                        if (sampleTrack == videoTrackIdx || videoTrackIdx == -1) break
                        extractor.advance()
                        continue
                    }

                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break

                    val dstTrack = trackMap[sampleTrack]
                    if (dstTrack != null) {
                        val flags = extractor.sampleFlags
                        val isVideo = sampleTrack == videoTrackIdx

                        // Ensure trimmed video starts cleanly on a sync frame
                        if (videoTrackIdx >= 0 && !videoWritten) {
                            if (!isVideo || (flags and MediaExtractor.SAMPLE_FLAG_SYNC) == 0) {
                                extractor.advance()
                                continue
                            }
                            videoWritten = true
                        }

                        if (basePtsUs < 0L) basePtsUs = sampleTimeUs
                        val prevPts = lastTrackPts[dstTrack] ?: -1L
                        val relPts = (sampleTimeUs - basePtsUs).coerceAtLeast(if (prevPts >= 0L) prevPts + 1L else 0L)
                        lastTrackPts[dstTrack] = relPts
                        if (relPts > maxWrittenPtsUs) maxWrittenPtsUs = relPts

                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = relPts
                        info.flags = mapExtractorFlagsToCodecFlags(flags)

                        buffer.position(0)
                        buffer.limit(size)
                        activeMuxer.writeSampleData(dstTrack, buffer, info)
                    }

                    extractor.advance()
                }

                activeMuxer.stop()
                saved = maxWrittenPtsUs > 0L

                if (saved) {
                    val finalizeValues = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                        put(MediaStore.Video.Media.DURATION, maxWrittenPtsUs / 1000L)
                    }
                    context.contentResolver.update(uri, finalizeValues, null, null)
                }
            }

            if (saved) {
                Result.success(uri)
            } else {
                outputUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
                Result.failure(IllegalStateException("Selected trim range contained no keyframes"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lossless trim failed", e)
            outputUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            Result.failure(e)
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Extracts the AAC audio track from a recorded MP4 video into Music/OpticRec as .m4a losslessly.
     */
    suspend fun extractAudioLossless(
        context: Context,
        sourceUri: Uri,
        sourceDisplayName: String
    ): Result<Uri> = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var outputUri: Uri? = null
        var saved = false

        try {
            extractor.setDataSource(context, sourceUri, null)

            var audioTrackIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    audioFormat = fmt
                    break
                }
            }

            if (audioTrackIdx < 0 || audioFormat == null) {
                return@withContext Result.failure(IllegalStateException("This video has no audio track"))
            }

            val baseTitle = sourceDisplayName
                .removeSuffix(".mp4").removeSuffix(".MP4")
                .ifBlank { "OpticRec_Audio" } + "_Audio"
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "$baseTitle.m4a")
                put(MediaStore.Audio.Media.TITLE, baseTitle)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MUSIC}/${RecordingsRepository.ALBUM_FOLDER}"
                )
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create audio output entry")
            outputUri = uri

            val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Unable to open audio descriptor")

            pfd.use { descriptor ->
                val activeMuxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = activeMuxer
                extractor.selectTrack(audioTrackIdx)
                val dstTrack = activeMuxer.addTrack(audioFormat)
                activeMuxer.start()

                val buffer = ByteBuffer.allocateDirect(256 * 1024)
                val info = MediaCodec.BufferInfo()
                var basePtsUs = -1L
                var lastPtsUs = -1L
                var frames = 0

                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val pts = extractor.sampleTime
                    if (pts < 0L) break

                    if (basePtsUs < 0L) basePtsUs = pts
                    val relPts = (pts - basePtsUs).coerceAtLeast(if (lastPtsUs >= 0L) lastPtsUs + 1L else 0L)
                    lastPtsUs = relPts

                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = relPts
                    info.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)

                    buffer.position(0)
                    buffer.limit(size)
                    activeMuxer.writeSampleData(dstTrack, buffer, info)
                    frames++
                    extractor.advance()
                }

                activeMuxer.stop()
                saved = frames > 0

                if (saved) {
                    val finalizeValues = ContentValues().apply {
                        put(MediaStore.Audio.Media.IS_PENDING, 0)
                        if (lastPtsUs > 0L) put(MediaStore.Audio.Media.DURATION, lastPtsUs / 1000L)
                    }
                    context.contentResolver.update(uri, finalizeValues, null, null)
                }
            }

            if (saved) {
                Result.success(uri)
            } else {
                outputUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
                Result.failure(IllegalStateException("Audio track was empty"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio extraction failed", e)
            outputUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            Result.failure(e)
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun readVideoRotation(context: Context, uri: Uri): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            0
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun mapExtractorFlagsToCodecFlags(extractorFlags: Int): Int {
        var codecFlags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        return codecFlags
    }
}
