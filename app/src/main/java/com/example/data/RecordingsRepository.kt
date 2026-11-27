package com.example.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.content.FileProvider
import com.example.model.RecordedVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class RecordingsRepository(private val context: Context) {

    companion object {
        const val ALBUM_FOLDER = "OpticRec"
    }

    private data class VideoMeta(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val fps: Int
    )

    private val thumbnailCache = object : LruCache<String, Bitmap>(24) {}
    private val metaCache = ConcurrentHashMap<String, VideoMeta>()

    suspend fun loadRecordings(): List<RecordedVideo> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryMediaStoreRecordings()
        } else {
            queryLegacyRecordings()
        }
    }

    private fun queryMediaStoreRecordings(): List<RecordedVideo> {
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
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue

                    val cacheKey = "$id:$size"
                    val cachedMeta = metaCache[cacheKey] ?: extractMetaFromUri(uri).also {
                        metaCache[cacheKey] = it
                    }

                    val cursorDuration = cursor.getLong(durCol)
                    val cursorWidth = cursor.getInt(widthCol)
                    val cursorHeight = cursor.getInt(heightCol)

                    val durationMs = if (cursorDuration > 0L) cursorDuration else cachedMeta.durationMs
                    val width = if (cachedMeta.width > 0) cachedMeta.width else cursorWidth
                    val height = if (cachedMeta.height > 0) cachedMeta.height else cursorHeight

                    recordings += RecordedVideo(
                        id = id,
                        uri = uri,
                        displayName = cursor.getString(nameCol) ?: "Recording.mp4",
                        durationMs = durationMs,
                        sizeBytes = size,
                        dateAddedSec = cursor.getLong(dateCol),
                        width = width,
                        height = height,
                        fps = cachedMeta.fps,
                        mimeType = cursor.getString(mimeCol) ?: "video/mp4"
                    )
                }
            }
        }
        return recordings
    }

    private fun queryLegacyRecordings(): List<RecordedVideo> {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), ALBUM_FOLDER)
        if (!dir.exists()) return emptyList()

        return dir.listFiles()
            ?.filter { it.isFile && it.extension.equals("mp4", ignoreCase = true) && it.length() > 0L }
            ?.sortedByDescending { it.lastModified() }
            ?.mapIndexed { idx, file ->
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val cacheKey = "${file.absolutePath}:${file.length()}"
                val meta = metaCache[cacheKey] ?: extractMeta(file.absolutePath).also {
                    metaCache[cacheKey] = it
                }
                RecordedVideo(
                    id = file.hashCode().toLong() + idx,
                    uri = uri,
                    displayName = file.name,
                    durationMs = meta.durationMs,
                    sizeBytes = file.length(),
                    dateAddedSec = file.lastModified() / 1000L,
                    width = meta.width,
                    height = meta.height,
                    fps = meta.fps,
                    mimeType = "video/mp4"
                )
            }
            ?: emptyList()
    }

    private fun extractMetaFromUri(uri: Uri): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            readRetrieverMeta(retriever)
        } catch (_: Exception) {
            VideoMeta(0L, 0, 0, 0)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractMeta(path: String): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            readRetrieverMeta(retriever)
        } catch (_: Exception) {
            VideoMeta(0L, 0, 0, 0)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readRetrieverMeta(retriever: MediaMetadataRetriever): VideoMeta {
        val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            ?.toIntOrNull() ?: 0
        val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            ?.toIntOrNull() ?: 0
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toIntOrNull() ?: 0
        val (w, h) = if (rotation == 90 || rotation == 270) rawH to rawW else rawW to rawH

        val measuredFps = computeTrueFps(retriever, dur)
        return VideoMeta(durationMs = dur, width = w, height = h, fps = measuredFps)
    }

    private fun computeTrueFps(retriever: MediaMetadataRetriever, durationMs: Long): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && durationMs >= 300L) {
            val frameCount = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT
            )?.toLongOrNull()
            if (frameCount != null && frameCount > 0L) {
                val avgFps = (frameCount * 1000.0 / durationMs.toDouble()).roundToInt()
                if (avgFps in 1..240) return avgFps
            }
        }
        val captureRate = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
        )?.toDoubleOrNull()?.roundToInt()
        if (captureRate != null && captureRate in 1..240) return captureRate
        return 0
    }

    suspend fun loadThumbnail(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val key = uri.toString()
        thumbnailCache.get(key)?.let { return@withContext it }

        val bitmap: Bitmap? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(uri, Size(480, 270), null)
            } else {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } finally {
                    runCatching { retriever.release() }
                }
            }
        }.getOrNull()

        if (bitmap != null) {
            thumbnailCache.put(key, bitmap)
        }
        bitmap
    }

    suspend fun deleteRecording(video: RecordedVideo): Boolean = withContext(Dispatchers.IO) {
        thumbnailCache.remove(video.uri.toString())
        metaCache.remove("${video.id}:${video.sizeBytes}")
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.delete(video.uri, null, null) > 0
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), ALBUM_FOLDER)
                File(dir, video.displayName).delete()
            }
        }.getOrDefault(false)
    }

    suspend fun renameRecording(video: RecordedVideo, newBaseName: String): Boolean =
        withContext(Dispatchers.IO) {
            val sanitized = newBaseName.trim()
                .replace(Regex("[^A-Za-z0-9._\\- ]"), "")
                .removeSuffix(".mp4")
                .ifBlank { return@withContext false }
            val finalName = "$sanitized.mp4"

            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, finalName)
                    }
                    context.contentResolver.update(video.uri, values, null, null) > 0
                } else {
                    val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), ALBUM_FOLDER)
                    val oldFile = File(dir, video.displayName)
                    val newFile = File(dir, finalName)
                    oldFile.renameTo(newFile)
                }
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
