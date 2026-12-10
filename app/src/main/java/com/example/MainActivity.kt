package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.AudioSourceOption
import com.example.model.CaptureMode
import com.example.model.RecordedVideo
import com.example.model.RecordingState
import com.example.service.QuickRecordTileService
import com.example.ui.CaptureScreen
import com.example.ui.ClipTrimmerSheet
import com.example.ui.HardwareSpecsSheet
import com.example.ui.LibraryScreen
import com.example.ui.MainViewModel
import com.example.ui.VideoPlayerDialog
import com.example.ui.theme.OpticRecTheme
import com.example.ui.theme.OpticRecThemeTokens

private enum class AppTab {
    CAPTURE, LIBRARY
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val quickStartTrigger = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        preferHighestRefreshRateMode()
        handleIncomingIntent(intent)

        setContent {
            OpticRecTheme {
                OpticRecApp(
                    viewModel = viewModel,
                    quickStartRequested = quickStartTrigger.value,
                    onConsumeQuickStart = { quickStartTrigger.value = false },
                    onMinimizeApp = { moveTaskToBack(true) },
                    onOpenBatterySettings = { openBatteryUnrestrictedSettings() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        preferHighestRefreshRateMode()
        viewModel.refreshHardwareProfile()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun preferHighestRefreshRateMode() {
        runCatching {
            val activeDisplay = display ?: return
            val currentMode = activeDisplay.mode
            val bestMode = activeDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
            if (bestMode != null && bestMode.modeId != currentMode.modeId) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = bestMode.modeId
                }
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(QuickRecordTileService.EXTRA_QUICK_START, false) == true) {
            intent.removeExtra(QuickRecordTileService.EXTRA_QUICK_START)
            quickStartTrigger.value = true
        }
    }

    private fun openBatteryUnrestrictedSettings() {
        val appDetailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(appDetailsIntent) }.onFailure {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }
}

@Composable
private fun OpticRecApp(
    viewModel: MainViewModel,
    quickStartRequested: Boolean,
    onConsumeQuickStart: () -> Unit,
    onMinimizeApp: () -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    val palette = OpticRecThemeTokens.palette
    val context = LocalContext.current
    val configuration = LocalConfiguration.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val hardwareProfile by viewModel.hardwareProfile.collectAsStateWithLifecycle()
    val resolvedConfig by viewModel.resolvedConfig.collectAsStateWithLifecycle()
    val recordingState by viewModel.recordingState.collectAsStateWithLifecycle()
    val recordings by viewModel.recordings.collectAsStateWithLifecycle()
    val isLoadingRecordings by viewModel.isLoadingRecordings.collectAsStateWithLifecycle()
    val isProcessingClip by viewModel.isProcessingClip.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.CAPTURE) }
    var showHardwareSheet by remember { mutableStateOf(false) }
    var playingVideo by remember { mutableStateOf<RecordedVideo?>(null) }
    var trimmingVideo by remember { mutableStateOf<RecordedVideo?>(null) }
    var isAwaitingConsent by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(configuration.orientation, configuration.screenWidthDp, configuration.screenHeightDp) {
        viewModel.refreshHardwareProfile()
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessages.collect { notification ->
            val result = snackbarHostState.showSnackbar(
                message = notification.message,
                actionLabel = if (notification.showLibraryAction) "View" else null,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed && notification.showLibraryAction) {
                currentTab = AppTab.LIBRARY
                viewModel.refreshRecordings()
            }
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        isAwaitingConsent = false
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            viewModel.startRecordingWithProjection(
                resultCode = result.resultCode,
                data = data,
                onReadyToMinimize = onMinimizeApp
            )
        } else {
            viewModel.emitMessage(context.getString(R.string.error_capture_cancelled))
        }
    }

    fun launchProjectionPrompt() {
        val mgr = context.getSystemService(MediaProjectionManager::class.java)
        val captureIntent = mgr.createScreenCaptureIntent(
            MediaProjectionConfig.createConfigForDefaultDisplay()
        )
        isAwaitingConsent = true
        runCatching {
            projectionLauncher.launch(captureIntent)
        }.onFailure {
            isAwaitingConsent = false
            viewModel.emitMessage(context.getString(R.string.error_capture_cancelled))
        }
    }

    fun startCaptureAfterPermissions() {
        if (settings.requiresMediaProjection) {
            launchProjectionPrompt()
        } else {
            isAwaitingConsent = false
            viewModel.startRecordingWithProjection(
                resultCode = Activity.RESULT_OK,
                data = null,
                onReadyToMinimize = onMinimizeApp
            )
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val effectiveAudio = settings.effectiveAudioSource
        val audioRequested = effectiveAudio.requiresAudioPermission
        val audioGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

        if (settings.captureMode == CaptureMode.AUDIO_ONLY) {
            if (!audioGranted) {
                isAwaitingConsent = false
                viewModel.emitMessage(context.getString(R.string.error_audio_only_permission_needed))
                return@rememberLauncherForActivityResult
            }
            startCaptureAfterPermissions()
            return@rememberLauncherForActivityResult
        }

        if (audioRequested && !audioGranted) {
            viewModel.setAudioSource(AudioSourceOption.MUTE)
            viewModel.emitMessage(context.getString(R.string.error_audio_permission_needed))
        }
        launchProjectionPrompt()
    }

    fun requestPermissionsAndStartCapture() {
        if (isAwaitingConsent) return
        if (recordingState !is RecordingState.Idle && recordingState !is RecordingState.Error) return
        val effectiveAudio = settings.effectiveAudioSource
        val needed = mutableListOf<String>()
        if (effectiveAudio.requiresAudioPermission &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }

        if (needed.isNotEmpty()) {
            isAwaitingConsent = true
            runCatching {
                permissionLauncher.launch(needed.toTypedArray())
            }.onFailure {
                isAwaitingConsent = false
            }
        } else {
            startCaptureAfterPermissions()
        }
    }

    LaunchedEffect(quickStartRequested) {
        if (quickStartRequested) {
            onConsumeQuickStart()
            currentTab = AppTab.CAPTURE
            if (recordingState is RecordingState.Idle || recordingState is RecordingState.Error) {
                requestPermissionsAndStartCapture()
            }
        }
    }

    BackHandler(enabled = currentTab == AppTab.LIBRARY) {
        currentTab = AppTab.CAPTURE
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = palette.amoledBlack,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavRail) {
                    Column {
                        HorizontalDivider(color = palette.outlineSubtle)
                        NavigationBar(
                            containerColor = palette.amoledBlack,
                            windowInsets = WindowInsets.navigationBars,
                            tonalElevation = 0.dp
                        ) {
                            NavigationBarItem(
                                selected = currentTab == AppTab.CAPTURE,
                                onClick = { currentTab = AppTab.CAPTURE },
                                icon = {
                                    Icon(
                                        imageVector = if (currentTab == AppTab.CAPTURE) {
                                            Icons.Rounded.RadioButtonChecked
                                        } else {
                                            Icons.Outlined.RadioButtonChecked
                                        },
                                        contentDescription = stringResource(R.string.nav_capture)
                                    )
                                },
                                label = { Text(stringResource(R.string.nav_capture)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = palette.opticalWhite,
                                    selectedTextColor = palette.opticalWhite,
                                    indicatorColor = palette.opticalWhiteContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_tab_capture")
                            )
                            NavigationBarItem(
                                selected = currentTab == AppTab.LIBRARY,
                                onClick = {
                                    currentTab = AppTab.LIBRARY
                                    viewModel.refreshRecordings()
                                },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (recordings.isNotEmpty()) {
                                                Badge(
                                                    containerColor = palette.opticalWhite,
                                                    contentColor = palette.amoledBlack
                                                ) {
                                                    Text(text = recordings.size.coerceAtMost(99).toString())
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = if (currentTab == AppTab.LIBRARY) {
                                                Icons.Rounded.VideoLibrary
                                            } else {
                                                Icons.Outlined.VideoLibrary
                                            },
                                            contentDescription = stringResource(R.string.nav_library)
                                        )
                                    }
                                },
                                label = { Text(stringResource(R.string.nav_library)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = palette.opticalWhite,
                                    selectedTextColor = palette.opticalWhite,
                                    indicatorColor = palette.opticalWhiteContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_tab_library")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = palette.amoledBlack,
                        modifier = Modifier.statusBarsPadding()
                    ) {
                        NavigationRailItem(
                            selected = currentTab == AppTab.CAPTURE,
                            onClick = { currentTab = AppTab.CAPTURE },
                            icon = {
                                Icon(
                                    imageVector = if (currentTab == AppTab.CAPTURE) {
                                        Icons.Rounded.RadioButtonChecked
                                    } else {
                                        Icons.Outlined.RadioButtonChecked
                                    },
                                    contentDescription = stringResource(R.string.nav_capture)
                                )
                            },
                            label = { Text(stringResource(R.string.nav_capture)) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = palette.opticalWhite,
                                selectedTextColor = palette.opticalWhite,
                                indicatorColor = palette.opticalWhiteContainer
                            ),
                            modifier = Modifier.testTag("nav_rail_capture")
                        )
                        NavigationRailItem(
                            selected = currentTab == AppTab.LIBRARY,
                            onClick = {
                                currentTab = AppTab.LIBRARY
                                viewModel.refreshRecordings()
                            },
                            icon = {
                                Icon(
                                    imageVector = if (currentTab == AppTab.LIBRARY) {
                                        Icons.Rounded.VideoLibrary
                                    } else {
                                        Icons.Outlined.VideoLibrary
                                    },
                                    contentDescription = stringResource(R.string.nav_library)
                                )
                            },
                            label = { Text(stringResource(R.string.nav_library)) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = palette.opticalWhite,
                                selectedTextColor = palette.opticalWhite,
                                indicatorColor = palette.opticalWhiteContainer
                            ),
                            modifier = Modifier.testTag("nav_rail_library")
                        )
                    }
                }

                Crossfade(
                    targetState = currentTab,
                    animationSpec = tween(durationMillis = 160),
                    label = "tab_crossfade",
                    modifier = Modifier.weight(1f)
                ) { tab ->
                    when (tab) {
                        AppTab.CAPTURE -> {
                            CaptureScreen(
                                settings = settings,
                                hardwareProfile = hardwareProfile,
                                resolvedConfig = resolvedConfig,
                                recordingState = recordingState,
                                onApplyPreset = viewModel::applyStudioPreset,
                                onSelectCaptureMode = viewModel::setCaptureMode,
                                onSelectResolution = viewModel::setResolution,
                                onSelectOrientation = viewModel::setOrientation,
                                onSelectAudioSource = viewModel::setAudioSource,
                                onSelectAudioQuality = viewModel::setAudioQuality,
                                onChangeInternalGain = viewModel::setInternalGain,
                                onChangeMicGain = viewModel::setMicGain,
                                onSelectFps = viewModel::setFpsOption,
                                onSelectCodec = viewModel::setCodecPreference,
                                onSelectQuality = viewModel::setBitrateQuality,
                                onSelectFramePacing = viewModel::setFramePacingMode,
                                onToggleGpuSharpness = viewModel::setGpuSharpnessBoost,
                                onSelectCountdown = viewModel::setCountdown,
                                onToggleAutoMinimize = viewModel::setAutoMinimize,
                                onStartCaptureClick = { requestPermissionsAndStartCapture() },
                                onStopCaptureClick = viewModel::stopRecording,
                                onPauseClick = viewModel::pauseRecording,
                                onResumeClick = viewModel::resumeRecording,
                                onCancelCountdownClick = viewModel::cancelCountdown,
                                onOpenHardwareSheet = { showHardwareSheet = true },
                                onOpenBatterySettings = onOpenBatterySettings,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        AppTab.LIBRARY -> {
                            LibraryScreen(
                                recordings = recordings,
                                isLoading = isLoadingRecordings,
                                isProcessingClip = isProcessingClip,
                                loadThumbnail = { uri -> viewModel.loadThumbnail(uri) },
                                loadAudioWaveform = { clip, bars -> viewModel.loadAudioWaveform(clip, bars) },
                                onRefresh = viewModel::refreshRecordings,
                                onPlayVideo = { playingVideo = it },
                                onShareVideo = { video ->
                                    val intent = viewModel.recordingsRepo.createShareIntent(video)
                                    context.startActivity(Intent.createChooser(intent, "Share recording"))
                                },
                                onTrimVideo = { trimmingVideo = it },
                                onExtractAudio = viewModel::extractAudioLossless,
                                onRenameVideo = viewModel::renameRecording,
                                onDeleteVideo = viewModel::deleteRecording,
                                onDeleteBatch = viewModel::deleteRecordingsBatch,
                                onNavigateToCapture = { currentTab = AppTab.CAPTURE },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }

    if (showHardwareSheet) {
        HardwareSpecsSheet(
            profile = hardwareProfile,
            resolved = resolvedConfig,
            settings = settings,
            onOpenBatterySettings = {
                showHardwareSheet = false
                onOpenBatterySettings()
            },
            onDismiss = { showHardwareSheet = false }
        )
    }

    playingVideo?.let { video ->
        VideoPlayerDialog(
            video = video,
            isProcessingClip = isProcessingClip,
            loadAudioWaveform = { clip, bars -> viewModel.loadAudioWaveform(clip, bars) },
            onDismiss = { playingVideo = null },
            onShare = {
                val intent = viewModel.recordingsRepo.createShareIntent(video)
                context.startActivity(Intent.createChooser(intent, "Share recording"))
            },
            onTrim = {
                playingVideo = null
                trimmingVideo = video
            },
            onExtractAudio = { viewModel.extractAudioLossless(video) },
            onOpenExternal = {
                val intent = viewModel.recordingsRepo.createExternalPlayIntent(video)
                runCatching { context.startActivity(intent) }.onFailure {
                    viewModel.emitMessage("No external player found")
                }
            }
        )
    }

    trimmingVideo?.let { video ->
        ClipTrimmerSheet(
            video = video,
            isProcessing = isProcessingClip,
            onConfirmTrim = { startMs, endMs ->
                viewModel.trimVideoLossless(video, startMs, endMs) {
                    trimmingVideo = null
                }
            },
            onDismiss = { trimmingVideo = null }
        )
    }
}
