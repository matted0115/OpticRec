package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.engine.HardwareEncoderDetector
import com.example.engine.ScreenRecordingEngine
import com.example.model.AudioSourceOption
import com.example.model.BitrateQuality
import com.example.model.CodecPreference
import com.example.model.FpsOption
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.RecordingState
import com.example.model.ResolutionOption
import com.example.ui.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class ScreenRecordService : Service() {

    companion object {
        private const val TAG = "ScreenRecordService"
        private const val CHANNEL_ID = "opticrec_recording_channel"
        private const val NOTIFICATION_ID = 4801
        private const val MIN_FREE_STORAGE_BYTES = 100L * 1024L * 1024L // 100 MB safety floor
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L // 6-hour safety ceiling

        const val ACTION_START = "com.example.action.START_RECORDING"
        const val ACTION_PAUSE = "com.example.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "com.example.action.RESUME_RECORDING"
        const val ACTION_STOP = "com.example.action.STOP_RECORDING"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_DATA_INTENT = "extra_data_intent"
        const val EXTRA_RESOLUTION = "extra_resolution"
        const val EXTRA_ORIENTATION = "extra_orientation"
        const val EXTRA_AUDIO_SOURCE = "extra_audio_source"
        const val EXTRA_FPS = "extra_fps"
        const val EXTRA_CODEC = "extra_codec"
        const val EXTRA_QUALITY = "extra_quality"

        fun createStartIntent(
            context: Context,
            resultCode: Int,
            data: Intent,
            settings: RecordingSettings
        ): Intent {
            return Intent(context, ScreenRecordService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA_INTENT, data)
                putExtra(EXTRA_RESOLUTION, settings.resolution.name)
                putExtra(EXTRA_ORIENTATION, settings.orientation.name)
                putExtra(EXTRA_AUDIO_SOURCE, settings.audioSource.name)
                putExtra(EXTRA_FPS, settings.fpsOption.name)
                putExtra(EXTRA_CODEC, settings.codecPreference.name)
                putExtra(EXTRA_QUALITY, settings.bitrateQuality.name)
            }
        }

        fun sendControlAction(context: Context, action: String) {
            val intent = Intent(context, ScreenRecordService::class.java).apply {
                this.action = action
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var engine: ScreenRecordingEngine? = null
    private var tickerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var activeElapsedMs = 0L
    private var lastTickRealtimeMs = 0L
    private var activeWidth = 0
    private var activeHeight = 0
    private var activeFps = 60
    private var activeCodecLabel = "H.264 HW"
    private var activeAudioLabel = "Internal"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_PAUSE -> handlePause()
            ACTION_RESUME -> handleResume()
            ACTION_STOP -> handleStop()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep foreground screen recording running seamlessly even if app is swiped from Recents
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireRecordingWakeLock() {
        releaseRecordingWakeLock()
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "OpticRec::CaptureWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }.onFailure {
            Log.w(TAG, "Unable to acquire recording wake lock", it)
        }
    }

    private fun releaseRecordingWakeLock() {
        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        }
        wakeLock = null
    }

    private fun handleStart(intent: Intent) {
        if (engine != null) return

        val freeBytes = HardwareEncoderDetector.getAvailableStorageBytes()
        if (freeBytes in 1 until MIN_FREE_STORAGE_BYTES) {
            RecordingSessionController.updateState(RecordingState.Idle)
            RecordingSessionController.emitEvent(
                RecordingEvent.Error(getString(R.string.error_low_storage))
            )
            stopSelf()
            return
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
        val projectionData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_DATA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DATA_INTENT)
        }

        if (projectionData == null) {
            RecordingSessionController.emitEvent(RecordingEvent.Error("Missing screen capture token"))
            stopSelf()
            return
        }

        val settings = RecordingSettings(
            resolution = intent.getStringExtra(EXTRA_RESOLUTION)
                ?.let { runCatching { ResolutionOption.valueOf(it) }.getOrNull() }
                ?: ResolutionOption.NATIVE_FULL,
            orientation = intent.getStringExtra(EXTRA_ORIENTATION)
                ?.let { runCatching { OrientationOption.valueOf(it) }.getOrNull() }
                ?: OrientationOption.AUTO,
            audioSource = intent.getStringExtra(EXTRA_AUDIO_SOURCE)
                ?.let { runCatching { AudioSourceOption.valueOf(it) }.getOrNull() }
                ?: AudioSourceOption.INTERNAL,
            fpsOption = intent.getStringExtra(EXTRA_FPS)
                ?.let { runCatching { FpsOption.valueOf(it) }.getOrNull() }
                ?: FpsOption.AUTO,
            codecPreference = intent.getStringExtra(EXTRA_CODEC)
                ?.let { stored ->
                    if (stored == "AUTO_BEST") CodecPreference.AUTO
                    else runCatching { CodecPreference.valueOf(stored) }.getOrNull()
                }
                ?: CodecPreference.AUTO,
            bitrateQuality = intent.getStringExtra(EXTRA_QUALITY)
                ?.let { runCatching { BitrateQuality.valueOf(it) }.getOrNull() }
                ?: BitrateQuality.ADAPTIVE
        )

        val hasAudioPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val effectiveAudio = if (settings.audioSource.requiresAudioPermission && !hasAudioPerm) {
            AudioSourceOption.MUTE
        } else {
            settings.audioSource
        }

        val resolvedConfig = HardwareEncoderDetector.resolveConfig(this, settings)
        activeWidth = resolvedConfig.width
        activeHeight = resolvedConfig.height
        activeFps = resolvedConfig.fps
        activeCodecLabel = resolvedConfig.codecDisplayLabel
        activeAudioLabel = effectiveAudio.shortLabel

        // CRITICAL for Android 14/15: startForeground with mediaProjection BEFORE getMediaProjection()
        val fgsType = computeForegroundServiceType(effectiveAudio, hasAudioPerm)
        val initialNotif = buildNotification(isPaused = false, elapsedMs = 0L, bytes = 0L)
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, initialNotif, fgsType)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start foreground service", e)
            RecordingSessionController.updateState(RecordingState.Idle)
            RecordingSessionController.emitEvent(
                RecordingEvent.Error("Could not start capture service: ${e.localizedMessage}")
            )
            stopSelf()
            return
        }

        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mediaProjection = try {
            projectionManager.getMediaProjection(resultCode, projectionData)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed", e)
            null
        }

        if (mediaProjection == null) {
            RecordingSessionController.updateState(RecordingState.Idle)
            RecordingSessionController.emitEvent(
                RecordingEvent.Error("Screen capture permission expired. Please try again.")
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        acquireRecordingWakeLock()

        val newEngine = ScreenRecordingEngine(
            context = this,
            mediaProjection = mediaProjection,
            encoderConfig = resolvedConfig,
            audioSource = effectiveAudio,
            onSystemProjectionStopped = {
                serviceScope.launch { handleStop() }
            },
            onError = { msg ->
                serviceScope.launch {
                    RecordingSessionController.emitEvent(RecordingEvent.Error(msg))
                    handleStop()
                }
            }
        )

        try {
            newEngine.start()
            engine = newEngine
            activeWidth = newEngine.actualWidth
            activeHeight = newEngine.actualHeight
            activeFps = newEngine.actualFps
            activeCodecLabel = newEngine.activeCodecLabel
            activeElapsedMs = 0L
            lastTickRealtimeMs = SystemClock.elapsedRealtime()

            publishRecordingState(isPaused = false)
            updateNotification(isPaused = false)
            QuickRecordTileService.requestTileRefresh(this)
            startTicker()
        } catch (e: Exception) {
            Log.e(TAG, "Recording engine failed to start", e)
            releaseRecordingWakeLock()
            RecordingSessionController.updateState(RecordingState.Idle)
            RecordingSessionController.emitEvent(
                RecordingEvent.Error("Encoder error: ${e.localizedMessage ?: "Unsupported configuration"}")
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun handlePause() {
        val currentEngine = engine ?: return
        if (currentEngine.isPaused()) return

        currentEngine.pause()
        val now = SystemClock.elapsedRealtime()
        activeElapsedMs += (now - lastTickRealtimeMs).coerceAtLeast(0L)
        publishRecordingState(isPaused = true)
        updateNotification(isPaused = true)
        QuickRecordTileService.requestTileRefresh(this)
    }

    private fun handleResume() {
        val currentEngine = engine ?: return
        if (!currentEngine.isPaused()) return

        currentEngine.resume()
        lastTickRealtimeMs = SystemClock.elapsedRealtime()
        publishRecordingState(isPaused = false)
        updateNotification(isPaused = false)
        QuickRecordTileService.requestTileRefresh(this)
    }

    private fun handleStop() {
        val currentEngine = engine ?: run {
            releaseRecordingWakeLock()
            RecordingSessionController.updateState(RecordingState.Idle)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        engine = null
        tickerJob?.cancel()
        tickerJob = null

        RecordingSessionController.updateState(RecordingState.Finalizing)

        serviceScope.launch(Dispatchers.IO) {
            val savedUri = currentEngine.stopAndFinalize(deleteIncomplete = false)
            releaseRecordingWakeLock()
            RecordingSessionController.updateState(RecordingState.Idle)
            if (savedUri != null) {
                RecordingSessionController.emitEvent(RecordingEvent.Saved(savedUri))
            } else {
                RecordingSessionController.emitEvent(
                    RecordingEvent.Error("Recording stopped without saving frames.")
                )
            }
            QuickRecordTileService.requestTileRefresh(this@ScreenRecordService)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            var tickCount = 0
            while (isActive && engine != null) {
                val eng = engine ?: break
                val paused = eng.isPaused()
                if (!paused) {
                    val now = SystemClock.elapsedRealtime()
                    activeElapsedMs += (now - lastTickRealtimeMs).coerceAtLeast(0L)
                    lastTickRealtimeMs = now
                }
                publishRecordingState(isPaused = paused)

                tickCount++
                if (tickCount % 8 == 0) {
                    updateNotification(isPaused = paused)
                }
                if (tickCount % 80 == 0) {
                    val remaining = HardwareEncoderDetector.getAvailableStorageBytes()
                    if (remaining in 1 until MIN_FREE_STORAGE_BYTES) {
                        RecordingSessionController.emitEvent(
                            RecordingEvent.Error(getString(R.string.error_low_storage))
                        )
                        handleStop()
                        break
                    }
                }
                delay(125L)
            }
        }
    }

    private fun publishRecordingState(isPaused: Boolean) {
        val eng = engine
        RecordingSessionController.updateState(
            RecordingState.Recording(
                elapsedMs = activeElapsedMs,
                isPaused = isPaused,
                estimatedBytes = eng?.getBytesWritten() ?: 0L,
                audioLevel = if (isPaused) 0f else (eng?.getAudioLevel() ?: 0f),
                activeWidth = activeWidth,
                activeHeight = activeHeight,
                activeFps = activeFps,
                measuredFps = if (isPaused) 0 else (eng?.getMeasuredFps() ?: 0),
                activeCodecLabel = activeCodecLabel,
                activeAudioLabel = activeAudioLabel
            )
        )
    }

    private fun computeForegroundServiceType(
        audioSource: AudioSourceOption,
        hasAudioPerm: Boolean
    ): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                audioSource.requiresAudioPermission &&
                hasAudioPerm
            ) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            type
        } else {
            0
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
                setSound(null, null)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(isPaused: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(
            NOTIFICATION_ID,
            buildNotification(isPaused, activeElapsedMs, engine?.getBytesWritten() ?: 0L)
        )
    }

    private fun buildNotification(isPaused: Boolean, elapsedMs: Long, bytes: Long): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = getString(if (isPaused) R.string.notif_action_resume else R.string.notif_action_pause)
        val togglePendingIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenRecordService::class.java).apply { action = toggleAction },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ScreenRecordService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val timeText = formatTimecodeShort(elapsedMs)
        val sizeText = Formatters.formatFileSize(bytes)
        val title = getString(if (isPaused) R.string.notif_title_paused else R.string.notif_title_recording)
        val subtitle = "$timeText · ${activeWidth}×${activeHeight} · ${activeFps} FPS · $activeCodecLabel · $sizeText"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_record)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent)
            .addAction(0, toggleLabel, togglePendingIntent)
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun formatTimecodeShort(ms: Long): String {
        val totalSec = ms / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        engine?.let { active ->
            engine = null
            runCatching { active.stopAndFinalize(deleteIncomplete = false) }
            RecordingSessionController.updateState(RecordingState.Idle)
        }
        releaseRecordingWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
