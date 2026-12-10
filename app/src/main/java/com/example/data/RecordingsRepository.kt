package com.example.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.example.model.RecordedVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class RecordingsRepository(private val context: Context) {

    companion object {
        const val ALBUM_FOLDER = "OpticRec"
        private const val THUMB_CACHE_MAX_KB = 20 * 1024 // Bounded 20 MB thumbnail cache
    }

    private data class MediaMeta(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrateBps: Int,
        val codecLabel: String
    )

    private val thumbnailCache = object : LruCache<String, Bitmap>(THUMB_CACHE_MAX_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }
    private val metaCache = ConcurrentHashMap<String, MediaMeta>()

    suspend fun loadRecordings(): List<RecordedVideo> = withContext(Dispatchers.IO) {
        (queryMediaStoreVideos() + queryMediaStoreAudios())
            .sortedByDescending { it.dateAddedSec }
    }

    private fun queryMediaStoreVideos(): List<RecordedVideo> {
        val recordings = mutableListOf<RecordedVideo>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.RELATIVE_PATH
        )

        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
        val selectionArgs = arrayOf("%$ALBUM_FOLDER%")
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue

                    val cacheKey = "v:$id:$size"
                    val cachedMeta = metaCache[cacheKey] ?: extractMetaFromUri(uri, isAudioOnly = false).also {
                        metaCache[cacheKey] = it
                    }

                    val cursorDuration = cursor.getLong(durCol)
                    val cursorWidth = cursor.getInt(widthCol)
                    val cursorHeight = cursor.getInt(heightCol)

                    recordings += RecordedVideo(
                        id = id,
                        uri = uri,
                        displayName = cursor.getString(nameCol) ?: "Recording.mp4",
                        durationMs = if (cursorDuration > 0L) cursorDuration else cachedMeta.durationMs,
                        sizeBytes = size,
                        dateAddedSec = cursor.getLong(dateCol),
                        width = if (cachedMeta.width > 0) cachedMeta.width else cursorWidth,
                        height = if (cachedMeta.height > 0) cachedMeta.height else cursorHeight,
                        fps = cachedMeta.fps,
                        bitrateBps = cachedMeta.bitrateBps,
                        codecLabel = cachedMeta.codecLabel,
                        mimeType = cursor.getString(mimeCol) ?: "video/mp4",
                        isAudioOnly = false
                    )
                }
            }
        }
        return recordings
    }

    private fun queryMediaStoreAudios(): List<RecordedVideo> {
        val recordings = mutableListOf<RecordedVideo>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.RELATIVE_PATH
        )

        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Audio.Media.IS_PENDING} = 0"
        val selectionArgs = arrayOf("%$ALBUM_FOLDER%")
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue

                    val displayName = cursor.getString(nameCol) ?: "Audio.m4a"
                    val mime = cursor.getString(mimeCol) ?: if (displayName.endsWith(".wav", ignoreCase = true)) {
                        "audio/x-wav"
                    } else {
                        "audio/mp4"
                    }
                    val isWav = mime.contains("wav", ignoreCase = true) ||
                        displayName.endsWith(".wav", ignoreCase = true)

                    val cursorDuration = cursor.getLong(durCol)
                    val cacheKey = "a:$id:$size"
                    val meta = if (cursorDuration > 0L && isWav) {
                        MediaMeta(cursorDuration, 0, 0, 0, 1_536_000, "WAV PCM")
                    } else {
                        metaCache[cacheKey] ?: extractMetaFromUri(uri, isAudioOnly = true).also {
                            metaCache[cacheKey] = it
                        }
                    }

                    recordings += RecordedVideo(
                        id = id or (1L shl 52),
                        uri = uri,
                        displayName = displayName,
                        durationMs = if (cursorDuration > 0L) cursorDuration else meta.durationMs,
                        sizeBytes = size,
                        dateAddedSec = cursor.getLong(dateCol),
                        width = 0,
                        height = 0,
                        fps = 0,
                        bitrateBps = meta.bitrateBps,
                        codecLabel = if (isWav) "WAV 48kHz" else "M4A AAC",
                        mimeType = mime,
                        isAudioOnly = true
                    )
                }
            }
        }
        return recordings
    }

    private fun extractMetaFromUri(uri: Uri, isAudioOnly: Boolean): MediaMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            if (isAudioOnly) {
                MediaMeta(dur, 0, 0, 0, bitrate, "M4A AAC")
            } else {
                val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val (w, h) = if (rot == 90 || rot == 270) rawH to rawW else rawW to rawH
                val fps = computeTrueFps(retriever, dur)
                val codecLabel = probeVideoCodecLabel(uri)
                MediaMeta(dur, w, h, fps, bitrate, codecLabel)
            }
        } catch (_: Exception) {
            MediaMeta(0L, 0, 0, 0, 0, "")
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun probeVideoCodecLabel(uri: Uri): String {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    return when (mime) {
                        MediaFormat.MIMETYPE_VIDEO_AV1 -> "AV1"
                        MediaFormat.MIMETYPE_VIDEO_HEVC -> "HEVC"
                        MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
                        else -> ""
                    }
                }
            }
            ""
        } catch (_: Exception) {
            ""
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun computeTrueFps(retriever: MediaMetadataRetriever, durationMs: Long): Int {
        if (durationMs >= 300L) {
            val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
            if (frameCount != null && frameCount > 0L) {
                val avgFps = (frameCount * 1000.0 / durationMs.toDouble()).roundToInt()
                if (avgFps in 1..240) return avgFps
            }
        }
        val captureRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
            ?.toDoubleOrNull()?.roundToInt()
        if (captureRate != null && captureRate in 1..240) return captureRate
        return 0
    }

    suspend fun loadThumbnail(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val key = uri.toString()
        thumbnailCache.get(key)?.let { return@withContext it }

        val bitmap: Bitmap? = runCatching {
            context.contentResolver.loadThumbnail(uri, Size(720, 405), null)
        }.getOrNull()

        if (bitmap != null) {
            thumbnailCache.put(key, bitmap)
        }
        bitmap
    }

    suspend fun deleteRecording(video: RecordedVideo): Boolean = withContext(Dispatchers.IO) {
        thumbnailCache.remove(video.uri.toString())
        val rawId = video.id and ((1L shl 52) - 1L)
        metaCache.remove("v:$rawId:${video.sizeBytes}")
        metaCache.remove("a:$rawId:${video.sizeBytes}")
        runCatching {
            context.contentResolver.delete(video.uri, null, null) > 0
        }.getOrDefault(false)
    }

    suspend fun deleteRecordingsBatch(videos: List<RecordedVideo>): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        for (video in videos) {
            if (deleteRecording(video)) deleted++
        }
        deleted
    }

    suspend fun renameRecording(video: RecordedVideo, newBaseName: String): Boolean =
        withContext(Dispatchers.IO) {
            val ext = when {
                video.isLosslessWav -> ".wav"
                video.isAudioOnly -> ".m4a"
                else -> ".mp4"
            }
            val sanitized = newBaseName.trim()
                .replace(Regex("[^A-Za-z0-9._\\- ]"), "")
                .removeSuffix(".mp4").removeSuffix(".MP4")
                .removeSuffix(".m4a").removeSuffix(".M4A")
                .removeSuffix(".wav").removeSuffix(".WAV")
                .ifBlank { return@withContext false }
            val finalName = "$sanitized$ext"

            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                    if (video.isAudioOnly) {
                        put(MediaStore.Audio.Media.TITLE, sanitized)
                    }
                }
                context.contentResolver.update(video.uri, values, null, null) > 0
            }.getOrDefault(false)
        }

    fun createShareIntent(video: RecordedVideo): Intent {
        return Intent(Intent.ACTION_SEND).apply {
            type = video.mimeType
            putExtra(Intent.EXTRA_STREAM, video.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun createExternalPlayIntent(video: RecordedVideo): Intent {
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(video.uri, video.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
