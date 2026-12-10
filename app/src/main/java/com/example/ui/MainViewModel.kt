package com.example.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.RecordingsRepository
import com.example.data.SettingsRepository
import com.example.engine.ClipStudioProcessor
import com.example.engine.HardwareEncoderDetector
import com.example.engine.WaveformAnalyzer
import com.example.model.AudioQualityOption
import com.example.model.AudioSourceOption
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.CountdownOption
import com.example.model.FpsOption
import com.example.model.FramePacingMode
import com.example.model.HardwareProfile
import com.example.model.OrientationOption
import com.example.model.RecordedVideo
import com.example.model.RecordingSettings
import com.example.model.RecordingState
import com.example.model.ResolutionOption
import com.example.model.ResolvedEncoderConfig
import com.example.model.StudioPreset
import com.example.service.RecordingEvent
import com.example.service.RecordingSessionController
import com.example.service.ScreenRecordService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiNotification(
    val message: String,
    val showLibraryAction: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepo = SettingsRepository(appContext)
    val recordingsRepo = RecordingsRepository(appContext)

    val settings: StateFlow<RecordingSettings> = settingsRepo.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = RecordingSettings()
        )

    // Instant zero-jank initial profile; full MediaCodecList scan runs off-main-thread in init
    private val _hardwareProfile = MutableStateFlow(
        HardwareEncoderDetector.buildFastInitialProfile(appContext)
    )
    val hardwareProfile: StateFlow<HardwareProfile> = _hardwareProfile.asStateFlow()

    private data class DisplayGeometryKey(
        val width: Int,
        val height: Int,
        val densityDpi: Int,
        val currentHz: Int,
        val maxHz: Int,
        val av1Ready: Boolean
    )

    val resolvedConfig: StateFlow<ResolvedEncoderConfig> = combine(
        settings,
        hardwareProfile
            .map {
                DisplayGeometryKey(
                    width = it.nativeWidth,
                    height = it.nativeHeight,
                    densityDpi = it.densityDpi,
                    currentHz = it.currentRefreshRateHz,
                    maxHz = it.maxRefreshRateHz,
                    av1Ready = it.supportsAv1Hw
                )
            }
            .distinctUntilChanged()
    ) { currentSettings, _ ->
        HardwareEncoderDetector.resolveConfig(appContext, currentSettings)
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = HardwareEncoderDetector.buildFastInitialConfig(appContext)
    )

    val recordingState: StateFlow<RecordingState> = RecordingSessionController.state

    private val _recordings = MutableStateFlow<List<RecordedVideo>>(emptyList())
    val recordings: StateFlow<List<RecordedVideo>> = _recordings.asStateFlow()

    private val _isLoadingRecordings = MutableStateFlow(false)
    val isLoadingRecordings: StateFlow<Boolean> = _isLoadingRecordings.asStateFlow()

    private val _isProcessingClip = MutableStateFlow(false)
    val isProcessingClip: StateFlow<Boolean> = _isProcessingClip.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<UiNotification>(extraBufferCapacity = 6)
    val snackbarMessages: SharedFlow<UiNotification> = _snackbarMessages.asSharedFlow()

    private var countdownJob: Job? = null

    init {
        viewModelScope.launch {
            settingsRepo.migrateLegacyDefaultsIfNeeded()
        }
        refreshHardwareProfile()
        refreshRecordings()
        viewModelScope.launch {
            RecordingSessionController.events.collect { event ->
                when (event) {
                    is RecordingEvent.Saved -> {
                        val savedMsgRes = if (event.isAudioOnly) {
                            R.string.msg_audio_saved
                        } else {
                            R.string.msg_recording_saved
                        }
                        _snackbarMessages.tryEmit(
                            UiNotification(
                                message = appContext.getString(savedMsgRes),
                                showLibraryAction = true
                            )
                        )
                        refreshHardwareProfile()
                        refreshRecordings()
                    }
                    is RecordingEvent.Error -> {
                        _snackbarMessages.tryEmit(UiNotification(event.message))
                    }
                }
            }
        }
    }

    fun refreshHardwareProfile() {
        viewModelScope.launch {
            val updated = withContext(Dispatchers.Default) {
                HardwareEncoderDetector.detectHardwareProfile(appContext)
            }
            _hardwareProfile.value = updated
        }
    }

    fun applyStudioPreset(preset: StudioPreset) {
        viewModelScope.launch {
            settingsRepo.applyPreset(preset, settings.value)
            _snackbarMessages.tryEmit(UiNotification("${preset.label} preset active"))
        }
    }

    fun setCaptureMode(mode: CaptureMode) {
        viewModelScope.launch { settingsRepo.setCaptureMode(mode) }
    }

    fun setResolution(option: ResolutionOption) {
        viewModelScope.launch { settingsRepo.setResolution(option) }
    }

    fun setOrientation(option: OrientationOption) {
        viewModelScope.launch { settingsRepo.setOrientation(option) }
    }

    fun setAudioSource(option: AudioSourceOption) {
        viewModelScope.launch { settingsRepo.setAudioSource(option) }
    }

    fun setAudioQuality(option: AudioQualityOption) {
        viewModelScope.launch { settingsRepo.setAudioQuality(option) }
    }

    fun setInternalGain(gain: Float) {
        viewModelScope.launch { settingsRepo.setInternalGain(gain) }
    }

    fun setMicGain(gain: Float) {
        viewModelScope.launch { settingsRepo.setMicGain(gain) }
    }

    fun setFpsOption(option: FpsOption) {
        viewModelScope.launch { settingsRepo.setFpsOption(option) }
    }

    fun setCodecPreference(option: CodecPreference) {
        viewModelScope.launch { settingsRepo.setCodecPreference(option) }
    }

    fun setBitrateQuality(option: BitrateQuality) {
        viewModelScope.launch { settingsRepo.setBitrateQuality(option) }
    }

    fun setFramePacingMode(mode: FramePacingMode) {
        viewModelScope.launch { settingsRepo.setFramePacingMode(mode) }
    }

    fun setGpuSharpnessBoost(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setGpuSharpnessBoost(enabled) }
    }

    fun setCountdown(option: CountdownOption) {
        viewModelScope.launch { settingsRepo.setCountdown(option) }
    }

    fun setAutoMinimize(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoMinimize(enabled) }
    }

    fun startRecordingWithProjection(
        resultCode: Int,
        data: Intent?,
        onReadyToMinimize: () -> Unit
    ) {
        val currentState = RecordingSessionController.state.value
        if (currentState is RecordingState.Recording ||
            currentState is RecordingState.Finalizing ||
            currentState is RecordingState.Countdown
        ) {
            return
        }
        val currentSettings = settings.value
        val countdownSeconds = currentSettings.countdown.seconds

        countdownJob?.cancel()
        if (countdownSeconds <= 0) {
            if (launchService(resultCode, data, currentSettings) && currentSettings.autoMinimizeOnStart) {
                onReadyToMinimize()
            }
            return
        }

        countdownJob = viewModelScope.launch {
            for (sec in countdownSeconds downTo 1) {
                RecordingSessionController.updateState(
                    RecordingState.Countdown(secondsRemaining = sec, totalSeconds = countdownSeconds)
                )
                delay(1000L)
            }
            if (launchService(resultCode, data, currentSettings) && currentSettings.autoMinimizeOnStart) {
                delay(180L)
                onReadyToMinimize()
            }
        }
    }

    fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        if (RecordingSessionController.state.value is RecordingState.Countdown) {
            RecordingSessionController.updateState(RecordingState.Idle)
        }
    }

    private fun launchService(
        resultCode: Int,
        data: Intent?,
        currentSettings: RecordingSettings
    ): Boolean {
        val intent = ScreenRecordService.createStartIntent(
            context = appContext,
            resultCode = resultCode,
            data = data,
            settings = currentSettings
        )
        return runCatching {
            ContextCompat.startForegroundService(appContext, intent)
            true
        }.onFailure { err ->
            RecordingSessionController.updateState(RecordingState.Idle)
            _snackbarMessages.tryEmit(
                UiNotification("Unable to launch capture service: ${err.localizedMessage ?: "Blocked"}")
            )
        }.getOrDefault(false)
    }

    fun pauseRecording() {
        ScreenRecordService.sendControlAction(appContext, ScreenRecordService.ACTION_PAUSE)
    }

    fun resumeRecording() {
        ScreenRecordService.sendControlAction(appContext, ScreenRecordService.ACTION_RESUME)
    }

    fun stopRecording() {
        ScreenRecordService.sendControlAction(appContext, ScreenRecordService.ACTION_STOP)
    }

    fun refreshRecordings() {
        viewModelScope.launch {
            if (_recordings.value.isEmpty()) {
                _isLoadingRecordings.value = true
            }
            _recordings.value = recordingsRepo.loadRecordings()
            _isLoadingRecordings.value = false
        }
    }

    suspend fun loadThumbnail(uri: Uri): Bitmap? = recordingsRepo.loadThumbnail(uri)

    suspend fun loadAudioWaveform(video: RecordedVideo, barCount: Int = 44): List<Float> {
        return WaveformAnalyzer.extractWaveform(
            context = appContext,
            uri = video.uri,
            isWav = video.isLosslessWav,
            barCount = barCount
        )
    }

    fun trimVideoLossless(
        video: RecordedVideo,
        startMs: Long,
        endMs: Long,
        onFinished: () -> Unit = {}
    ) {
        if (_isProcessingClip.value) return
        viewModelScope.launch {
            _isProcessingClip.value = true
            val result = ClipStudioProcessor.trimVideoLossless(
                context = appContext,
                sourceUri = video.uri,
                sourceDisplayName = video.displayName,
                startMs = startMs,
                endMs = endMs
            )
            _isProcessingClip.value = false
            result.onSuccess {
                refreshRecordings()
                refreshHardwareProfile()
                _snackbarMessages.tryEmit(UiNotification("Trimmed clip saved to Movies/OpticRec"))
                onFinished()
            }.onFailure { err ->
                _snackbarMessages.tryEmit(UiNotification(err.localizedMessage ?: "Trim failed"))
            }
        }
    }

    fun extractAudioLossless(video: RecordedVideo) {
        if (_isProcessingClip.value) return
        viewModelScope.launch {
            _isProcessingClip.value = true
            val result = ClipStudioProcessor.extractAudioLossless(
                context = appContext,
                sourceUri = video.uri,
                sourceDisplayName = video.displayName
            )
            _isProcessingClip.value = false
            result.onSuccess {
                refreshRecordings()
                _snackbarMessages.tryEmit(UiNotification("Extracted M4A saved to Music/OpticRec"))
            }.onFailure { err ->
                _snackbarMessages.tryEmit(UiNotification(err.localizedMessage ?: "Audio extraction failed"))
            }
        }
    }

    fun deleteRecording(video: RecordedVideo) {
        viewModelScope.launch {
            if (recordingsRepo.deleteRecording(video)) {
                refreshHardwareProfile()
                refreshRecordings()
                _snackbarMessages.tryEmit(UiNotification("Deleted ${video.displayName}"))
            } else {
                _snackbarMessages.tryEmit(UiNotification("Unable to delete recording"))
            }
        }
    }

    fun deleteRecordingsBatch(videos: List<RecordedVideo>) {
        if (videos.isEmpty()) return
        viewModelScope.launch {
            val count = recordingsRepo.deleteRecordingsBatch(videos)
            refreshHardwareProfile()
            refreshRecordings()
            _snackbarMessages.tryEmit(
                UiNotification(
                    if (count == 1) "Deleted 1 recording" else "Deleted $count recordings"
                )
            )
        }
    }

    fun renameRecording(video: RecordedVideo, newName: String) {
        viewModelScope.launch {
            if (recordingsRepo.renameRecording(video, newName)) {
                refreshRecordings()
                _snackbarMessages.tryEmit(UiNotification("Recording renamed"))
            } else {
                _snackbarMessages.tryEmit(UiNotification("Unable to rename recording"))
            }
        }
    }

    fun emitMessage(message: String) {
        _snackbarMessages.tryEmit(UiNotification(message))
    }

    override fun onCleared() {
        countdownJob?.cancel()
        super.onCleared()
    }
}
