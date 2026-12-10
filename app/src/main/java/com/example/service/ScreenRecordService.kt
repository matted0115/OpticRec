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
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.engine.AudioOnlyRecordingEngine
import com.example.engine.HardwareEncoderDetector
import com.example.engine.ScreenRecordingEngine
import com.example.model.AudioQualityOption
import com.example.model.AudioSourceOption
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.FpsOption
import com.example.model.FramePacingMode
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.RecordingState
import com.example.model.ResolutionOption
import com.example.ui.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class ScreenRecordService : Service() {

    companion object {
        private const val TAG = "ScreenRecordService"
        private const val CHANNEL_ID = "opticrec_recording_channel"
        private const val NOTIFICATION_ID = 4801
        private const val MIN_FREE_STORAGE_BYTES = 100L * 1024L * 1024L
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L

        const val ACTION_START = "com.example.action.START_RECORDING"
        const val ACTION_PAUSE = "com.example.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "com.example.action.RESUME_RECORDING"
        const val ACTION_STOP = "com.example.action.STOP_RECORDING"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_DATA_INTENT = "extra_data_intent"
        const val EXTRA_CAPTURE_MODE = "extra_capture_mode"
        const val EXTRA_RESOLUTION = "extra_resolution"
        const val EXTRA_ORIENTATION = "extra_orientation"
        const val EXTRA_AUDIO_SOURCE = "extra_audio_source"
        const val EXTRA_AUDIO_QUALITY = "extra_audio_quality"
        const val EXTRA_INTERNAL_GAIN = "extra_internal_gain"
        const val EXTRA_MIC_GAIN = "extra_mic_gain"
        const val EXTRA_FPS = "extra_fps"
        const val EXTRA_CODEC = "extra_codec"
        const val EXTRA_QUALITY = "extra_quality"
        const val EXTRA_PACING_MODE = "extra_pacing_mode"
        const val EXTRA_GPU_SHARPNESS = "extra_gpu_sharpness"

        fun createStartIntent(
            context: Context,
            resultCode: Int,
            data: Intent?,
            settings: RecordingSettings
        ): Intent {
            return Intent(context, ScreenRecordService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                if (data != null) {
                    putExtra(EXTRA_DATA_INTENT, data)
                }
                putExtra(EXTRA_CAPTURE_MODE, settings.captureMode.name)
                putExtra(EXTRA_RESOLUTION, settings.resolution.name)
                putExtra(EXTRA_ORIENTATION, settings.orientation.name)
                putExtra(EXTRA_AUDIO_SOURCE, settings.effectiveAudioSource.name)
                putExtra(EXTRA_AUDIO_QUALITY, settings.effectiveAudioQuality.name)
                putExtra(EXTRA_INTERNAL_GAIN, settings.internalGain)
                putExtra(EXTRA_MIC_GAIN, settings.micGain)
                putExtra(EXTRA_FPS, settings.fpsOption.name)
                putExtra(EXTRA_CODEC, settings.codecPreference.name)
                putExtra(EXTRA_QUALITY, settings.bitrateQuality.name)
                putExtra(EXTRA_PACING_MODE, settings.framePacingMode.name)
                putExtra(EXTRA_GPU_SHARPNESS, settings.gpuSharpnessBoost)
            }
        }

        fun sendControlAction(context: Context, action: String) {
            val intent = Intent(context, ScreenRecordService::class.java).apply {
                this.action = action
            }
            runCatching {
                context.startService(intent)
            }.onFailure { err ->
                Log.w(TAG, "Control action $action ignored (service inactive): ${err.message}")
                if (action == ACTION_STOP) {
                    RecordingSessionController.updateState(RecordingState.Idle)
                }
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var videoEngine: ScreenRecordingEngine? = null
    private var audioEngine: AudioOnlyRecordingEngine? = null
    private var startJob: Job? = null
    private var tickerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var isStarting = false

    private var activeElapsedMs = 0L
    private var lastTickRealtimeMs = 0L
    private var activeWidth = 0
    private var activeHeight = 0
    private var activeFps = 60
    private var activeCodecLabel = "H.264 HW"
    private var activeAudioLabel = "Internal"
    private var activePipelineLabel = "Zero-Copy Direct"
    private var activeIsAudioOnly = false

    private val hasActiveEngine: Boolean
        get() = videoEngine != null || audioEngine != null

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
        // Keep foreground capture running seamlessly even if swiped from Recents
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireRecordingWakeLock() {
        releaseRecordingWakeLock()
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpticRec::CaptureWakeLock").apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }.onFailure { Log.w(TAG, "Unable to acquire wake lock", it) }
    }

    private fun releaseRecordingWakeLock() {
        runCatching {
            wakeLock?.let { wl -> if (wl.isHeld) wl.release() }
        }
        wakeLock = null
    }

    private fun handleStart(intent: Intent) {
        if (hasActiveEngine || isStarting) return
        isStarting = true

        val settings = parseSettingsFromIntent(intent)
        val hasAudioPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val requestedAudio = settings.effectiveAudioSource
        if (settings.captureMode == CaptureMode.AUDIO_ONLY && !hasAudioPerm) {
            isStarting = false
            RecordingSessionController.updateState(RecordingState.Idle)
            RecordingSessionController.emitEvent(
                RecordingEvent.Error(getString(R.string.error_audio_only_permission_needed))
            )
            stopSelf()
            return
        }

        val effectiveAudio = if (requestedAudio.requiresAudioPermission && !hasAudioPerm) {
            AudioSourceOption.MUTE
        } else {
            requestedAudio
        }

        val needsProjection = settings.captureMode == CaptureMode.SCREEN_VIDEO || effectiveAudio.capturesInternal
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
        val projectionData: Intent? = intent.getParcelableExtra(EXTRA_DATA_INTENT, Intent::class.java)

        if (needsProjection && projectionData == null) {
            isStarting = false
            RecordingSessionController.updateState(RecordingState.Idle)
            RecordingSessionController.emitEvent(RecordingEvent.Error("Missing screen capture token"))
            stopSelf()
            return
        }

        activeIsAudioOnly = settings.captureMode == CaptureMode.AUDIO_ONLY
        activeAudioLabel = effectiveAudio.shortLabel
        activeCodecLabel = if (activeIsAudioOnly) settings.effectiveAudioQuality.label else "Initializing…"

        // Immediately enter foreground on Main thread BEFORE any encoder probing to guarantee zero ANR
        val fgsType = computeForegroundServiceType(needsProjection, effectiveAudio, hasAudioPerm)
        val initialNotif = buildNotification(isPaused = false, elapsedMs = 0L, bytes = 0L)
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, initialNotif, fgsType)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start foreground service", e)
            isStarting = false
            RecordingSessionController.updateState(RecordingState.Idle)
            RecordingSessionController.emitEvent(
                RecordingEvent.Error("Could not start capture service: ${e.localizedMessage}")
            )
            stopSelf()
            return
        }

        startJob = serviceScope.launch {
            try {
                val freeBytes = withContext(Dispatchers.IO) { HardwareEncoderDetector.getAvailableStorageBytes() }
                if (freeBytes in 1 until MIN_FREE_STORAGE_BYTES) {
                    abortStartWithError(getString(R.string.error_low_storage))
                    return@launch
                }

                val resolvedConfig = if (!activeIsAudioOnly) {
                    withContext(Dispatchers.Default) {
                        HardwareEncoderDetector.resolveConfig(this@ScreenRecordService, settings)
                    }
                } else {
                    null
                }

                val mediaProjection: MediaProjection? = if (needsProjection && projectionData != null) {
                    val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    runCatching { pm.getMediaProjection(resultCode, projectionData) }.getOrNull()
                } else {
                    null
                }

                if (needsProjection && mediaProjection == null) {
                    abortStartWithError("Capture permission expired. Please try again.")
                    return@launch
                }

                acquireRecordingWakeLock()

                if (activeIsAudioOnly) {
                    val newAudioEngine = AudioOnlyRecordingEngine(
                        context = this@ScreenRecordService,
                        mediaProjection = mediaProjection,
                        audioSource = effectiveAudio,
                        audioQuality = settings.effectiveAudioQuality,
                        internalGain = settings.internalGain,
                        micGain = settings.micGain,
                        onSystemProjectionStopped = { serviceScope.launch { handleStop() } },
                        onError = { msg ->
                            serviceScope.launch {
                                RecordingSessionController.emitEvent(RecordingEvent.Error(msg))
                                handleStop()
                            }
                        }
                    )
                    withContext(Dispatchers.IO) { newAudioEngine.start() }
                    audioEngine = newAudioEngine
                    activeWidth = 0
                    activeHeight = 0
                    activeFps = 0
                    activeCodecLabel = newAudioEngine.activeFormatLabel
                    activePipelineLabel = "Audio Studio"
                } else {
                    val cfg = resolvedConfig ?: throw IllegalStateException("Missing encoder configuration")
                    val projection = mediaProjection ?: throw IllegalStateException("Missing MediaProjection")
                    val newVideoEngine = ScreenRecordingEngine(
                        context = this@ScreenRecordService,
                        mediaProjection = projection,
                        encoderConfig = cfg,
                        audioSource = effectiveAudio,
                        audioQuality = settings.effectiveAudioQuality,
                        internalGain = settings.internalGain,
                        micGain = settings.micGain,
                        framePacingMode = settings.framePacingMode,
                        gpuSharpnessBoost = settings.gpuSharpnessBoost,
                        onSystemProjectionStopped = { serviceScope.launch { handleStop() } },
                        onError = { msg ->
                            serviceScope.launch {
                                RecordingSessionController.emitEvent(RecordingEvent.Error(msg))
                                handleStop()
                            }
                        }
                    )
                    withContext(Dispatchers.IO) { newVideoEngine.start() }
                    videoEngine = newVideoEngine
                    activeWidth = newVideoEngine.actualWidth
                    activeHeight = newVideoEngine.actualHeight
                    activeFps = newVideoEngine.actualFps
                    activeCodecLabel = newVideoEngine.activeCodecLabel
                    activePipelineLabel = newVideoEngine.activePipelineLabel
                }

                isStarting = false
                activeElapsedMs = 0L
                lastTickRealtimeMs = SystemClock.elapsedRealtime()
                publishRecordingState(isPaused = false)
                updateNotification(isPaused = false)
                QuickRecordTileService.requestTileRefresh(this@ScreenRecordService)
                startTicker()
            } catch (e: Exception) {
                Log.e(TAG, "Recording engine failed to start", e)
                abortStartWithError("Capture error: ${e.localizedMessage ?: "Unsupported configuration"}")
            }
        }
    }

    private fun abortStartWithError(message: String) {
        isStarting = false
        releaseRecordingWakeLock()
        RecordingSessionController.updateState(RecordingState.Idle)
        RecordingSessionController.emitEvent(RecordingEvent.Error(message))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun parseSettingsFromIntent(intent: Intent): RecordingSettings {
        val captureMode = intent.getStringExtra(EXTRA_CAPTURE_MODE)
            ?.let { runCatching { CaptureMode.valueOf(it) }.getOrNull() }
            ?: CaptureMode.SCREEN_VIDEO

        return RecordingSettings(
            captureMode = captureMode,
            resolution = intent.getStringExtra(EXTRA_RESOLUTION)
                ?.let { runCatching { ResolutionOption.valueOf(it) }.getOrNull() }
                ?: ResolutionOption.NATIVE_FULL,
            orientation = intent.getStringExtra(EXTRA_ORIENTATION)
                ?.let { runCatching { OrientationOption.valueOf(it) }.getOrNull() }
                ?: OrientationOption.AUTO,
            audioSource = intent.getStringExtra(EXTRA_AUDIO_SOURCE)
                ?.let { runCatching { AudioSourceOption.valueOf(it) }.getOrNull() }
                ?: AudioSourceOption.INTERNAL,
            audioQuality = intent.getStringExtra(EXTRA_AUDIO_QUALITY)
                ?.let { runCatching { AudioQualityOption.valueOf(it) }.getOrNull() }
                ?: AudioQualityOption.AAC_320,
            internalGain = intent.getFloatExtra(EXTRA_INTERNAL_GAIN, 1.0f).coerceIn(0f, 1.5f),
            micGain = intent.getFloatExtra(EXTRA_MIC_GAIN, 1.0f).coerceIn(0f, 1.5f),
            fpsOption = intent.getStringExtra(EXTRA_FPS)
                ?.let { runCatching { FpsOption.valueOf(it) }.getOrNull() }
                ?: FpsOption.AUTO,
            codecPreference = intent.getStringExtra(EXTRA_CODEC)
                ?.let { stored ->
                    if (stored == "AUTO_BEST") CodecPreference.AUTO
                    else runCatching { CodecPreference.valueOf(stored) }.getOrNull()
                } ?: CodecPreference.AUTO,
            bitrateQuality = intent.getStringExtra(EXTRA_QUALITY)
                ?.let { runCatching { BitrateQuality.valueOf(it) }.getOrNull() }
                ?: BitrateQuality.ADAPTIVE,
            framePacingMode = intent.getStringExtra(EXTRA_PACING_MODE)
                ?.let { runCatching { FramePacingMode.valueOf(it) }.getOrNull() }
                ?: FramePacingMode.ZERO_COPY_VFR,
            gpuSharpnessBoost = intent.getBooleanExtra(EXTRA_GPU_SHARPNESS, false)
        )
    }

    private fun handlePause() {
        val vEng = videoEngine
        val aEng = audioEngine
        if (vEng == null && aEng == null) return
        val currentlyPaused = vEng?.isPaused() ?: aEng?.isPaused() ?: return
        if (currentlyPaused) return

        vEng?.pause()
        aEng?.pause()
        val now = SystemClock.elapsedRealtime()
        activeElapsedMs += (now - lastTickRealtimeMs).coerceAtLeast(0L)
        publishRecordingState(isPaused = true)
        updateNotification(isPaused = true)
        QuickRecordTileService.requestTileRefresh(this)
    }

    private fun handleResume() {
        val vEng = videoEngine
        val aEng = audioEngine
        if (vEng == null && aEng == null) return
        val currentlyPaused = vEng?.isPaused() ?: aEng?.isPaused() ?: return
        if (!currentlyPaused) return

        vEng?.resume()
        aEng?.resume()
        lastTickRealtimeMs = SystemClock.elapsedRealtime()
        publishRecordingState(isPaused = false)
        updateNotification(isPaused = false)
        QuickRecordTileService.requestTileRefresh(this)
    }

    private fun handleStop() {
        startJob?.cancel()
        startJob = null
        isStarting = false

        val vEng = videoEngine
        val aEng = audioEngine
        if (vEng == null && aEng == null) {
            releaseRecordingWakeLock()
            RecordingSessionController.updateState(RecordingState.Idle)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        videoEngine = null
        audioEngine = null
        tickerJob?.cancel()
        tickerJob = null

        val wasAudioOnly = activeIsAudioOnly
        RecordingSessionController.updateState(RecordingState.Finalizing)

        serviceScope.launch {
            // NonCancellable guarantees muxer.stop() & IS_PENDING=0 finish even if service is destroyed mid-save
            val savedUri = withContext(Dispatchers.IO + NonCancellable) {
                vEng?.stopAndFinalize(deleteIncomplete = false)
                    ?: aEng?.stopAndFinalize(deleteIncomplete = false)
            }
            releaseRecordingWakeLock()
            RecordingSessionController.updateState(RecordingState.Idle)
            if (savedUri != null) {
                RecordingSessionController.emitEvent(RecordingEvent.Saved(savedUri, isAudioOnly = wasAudioOnly))
            } else {
                RecordingSessionController.emitEvent(
                    RecordingEvent.Error(
                        if (wasAudioOnly) "Audio capture stopped without saving samples."
                        else "Recording stopped without saving frames."
                    )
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
            while (isActive && hasActiveEngine) {
                val paused = videoEngine?.isPaused() ?: audioEngine?.isPaused() ?: break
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
                    val remaining = withContext(Dispatchers.IO) { HardwareEncoderDetector.getAvailableStorageBytes() }
                    if (remaining in 1 until MIN_FREE_STORAGE_BYTES) {
                        RecordingSessionController.emitEvent(RecordingEvent.Error(getString(R.string.error_low_storage)))
                        handleStop()
                        break
                    }
                }
                delay(125L)
            }
        }
    }

    private fun currentBytesWritten(): Long =
        videoEngine?.getBytesWritten() ?: audioEngine?.getBytesWritten() ?: 0L

    private fun publishRecordingState(isPaused: Boolean) {
        val levelL = if (isPaused) 0f else (videoEngine?.getAudioLevelLeft() ?: audioEngine?.getAudioLevelLeft() ?: 0f)
        val levelR = if (isPaused) 0f else (videoEngine?.getAudioLevelRight() ?: audioEngine?.getAudioLevelRight() ?: 0f)
        RecordingSessionController.updateState(
            RecordingState.Recording(
                elapsedMs = activeElapsedMs,
                isPaused = isPaused,
                estimatedBytes = currentBytesWritten(),
                audioLevel = maxOf(levelL, levelR),
                audioLevelLeft = levelL,
                audioLevelRight = levelR,
                activeWidth = activeWidth,
                activeHeight = activeHeight,
                activeFps = activeFps,
                measuredFps = if (isPaused || activeIsAudioOnly) 0 else (videoEngine?.getMeasuredFps() ?: 0),
                liveBitrateKbps = if (isPaused || activeIsAudioOnly) 0 else (videoEngine?.getLiveBitrateKbps() ?: 0),
                activeCodecLabel = activeCodecLabel,
                activeAudioLabel = activeAudioLabel,
                pipelineLabel = activePipelineLabel,
                isAudioOnly = activeIsAudioOnly
            )
        )
    }

    private fun computeForegroundServiceType(
        needsProjection: Boolean,
        audioSource: AudioSourceOption,
        hasAudioPerm: Boolean
    ): Int {
        var type = 0
        if (needsProjection) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (audioSource.requiresAudioPermission && hasAudioPerm) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        return type
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
            setSound(null, null)
        }
        runCatching { getSystemService(NotificationManager::class.java).createNotificationChannel(channel) }
    }

    private fun updateNotification(isPaused: Boolean) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(isPaused, activeElapsedMs, currentBytesWritten()))
        }
    }

    private fun buildNotification(isPaused: Boolean, elapsedMs: Long, bytes: Long): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = getString(if (isPaused) R.string.notif_action_resume else R.string.notif_action_pause)
        val togglePendingIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ScreenRecordService::class.java).apply { action = toggleAction },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPendingIntent = PendingIntent.getService(
            this, 2,
            Intent(this, ScreenRecordService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val timeText = formatTimecodeShort(elapsedMs)
        val sizeText = Formatters.formatFileSize(bytes)
        val title = when {
            activeIsAudioOnly && isPaused -> getString(R.string.notif_title_audio_paused)
            activeIsAudioOnly -> getString(R.string.notif_title_audio_recording)
            isPaused -> getString(R.string.notif_title_paused)
            else -> getString(R.string.notif_title_recording)
        }
        val subtitle = if (activeIsAudioOnly) {
            "$timeText · $activeAudioLabel · $activeCodecLabel · $sizeText"
        } else {
            "$timeText · ${activeWidth}×${activeHeight} · ${activeFps} FPS · $activeCodecLabel · $sizeText"
        }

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
        return String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
    }

    override fun onDestroy() {
        startJob?.cancel()
        tickerJob?.cancel()
        videoEngine?.let { active ->
            videoEngine = null
            runCatching { active.stopAndFinalize(deleteIncomplete = false) }
            RecordingSessionController.updateState(RecordingState.Idle)
        }
        audioEngine?.let { active ->
            audioEngine = null
            runCatching { active.stopAndFinalize(deleteIncomplete = false) }
            RecordingSessionController.updateState(RecordingState.Idle)
        }
        releaseRecordingWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
