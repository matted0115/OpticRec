package com.example.model

import android.net.Uri
import androidx.compose.runtime.Immutable

enum class CaptureMode(val label: String, val shortLabel: String) {
    SCREEN_VIDEO("Screen + Audio", "Screen"),
    AUDIO_ONLY("Audio Studio", "Audio Only")
}

enum class FpsOption(val label: String, val targetFps: Int?) {
    AUTO("Auto", null),
    FPS_60("60 FPS", 60),
    FPS_90("90 FPS", 90),
    FPS_120("120 FPS", 120)
}

enum class AudioSourceOption(val label: String, val shortLabel: String) {
    INTERNAL("Internal Audio", "Internal"),
    INTERNAL_AND_MIC("Internal + Mic", "Int + Mic"),
    MIC("Microphone", "Mic"),
    MUTE("Silent", "Mute");

    val requiresAudioPermission: Boolean
        get() = this != MUTE

    val capturesInternal: Boolean
        get() = this == INTERNAL || this == INTERNAL_AND_MIC

    val capturesMic: Boolean
        get() = this == MIC || this == INTERNAL_AND_MIC
}

enum class AudioQualityOption(
    val label: String,
    val shortLabel: String,
    val bitrateBps: Int,
    val isLosslessWav: Boolean = false
) {
    AAC_192("AAC 192 kbps", "192k", 192_000, false),
    AAC_256("AAC 256 kbps", "256k", 256_000, false),
    AAC_320("AAC 320 kbps", "320k", 320_000, false),
    PCM_WAV("WAV Lossless", "WAV", 1_536_000, true)
}

enum class ResolutionOption(val label: String, val shortLabel: String) {
    NATIVE_FULL("Original Native", "Original"),
    FHD_1080("1080p FHD", "1080p"),
    HD_720("720p HD", "720p"),
    SD_540("540p Compact", "540p")
}

enum class OrientationOption(val label: String) {
    AUTO("Auto"),
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape")
}

enum class CodecPreference(val label: String, val shortLabel: String) {
    AUTO("Auto (Best HW)", "Auto"),
    AVC_H264("H.264 (AVC)", "H.264"),
    HEVC_H265("H.265 (HEVC)", "H.265"),
    AV1("AV1 (HW)", "AV1")
}

enum class FramePacingMode(val label: String, val shortLabel: String, val description: String) {
    ZERO_COPY_VFR(
        label = "Zero-Copy Direct",
        shortLabel = "Direct",
        description = "Direct GPU surface path with 0% shader overhead and ultra-low battery draw."
    ),
    CFR_SYNC_LOCK(
        label = "CFR Sync Lock",
        shortLabel = "CFR Lock",
        description = "GLES 3.0 constant-frame-rate pacer for zero A/V drift in desktop video editors."
    )
}

/**
 * Encoder-aware bitrate tiers balanced for razor-sharp visually lossless video
 * without saturating mobile hardware VPU queues at 60/90/120 FPS.
 */
enum class BitrateQuality(val label: String, val ceilingFraction: Double) {
    STANDARD("Balanced", 0.45),
    HIGH("High", 0.68),
    ADAPTIVE("Original", 0.85),
    STUDIO("Master", 1.00)
}

enum class CountdownOption(val label: String, val seconds: Int) {
    OFF("Off", 0),
    THREE_SEC("3s", 3),
    FIVE_SEC("5s", 5)
}

enum class StudioPreset(val id: String, val label: String, val subtitle: String) {
    PRO_120("pro120", "Pro 120", "120 FPS · Direct"),
    CINEMA_MASTER("cinema", "Cinema", "HEVC · Master CFR"),
    CREATOR_MIX("creator", "Creator", "Int + Mic · Sharp"),
    LOSSLESS_AUDIO("wav", "WAV Studio", "48 kHz Lossless")
}

@Immutable
data class RecordingSettings(
    val captureMode: CaptureMode = CaptureMode.SCREEN_VIDEO,
    val resolution: ResolutionOption = ResolutionOption.NATIVE_FULL,
    val orientation: OrientationOption = OrientationOption.AUTO,
    val audioSource: AudioSourceOption = AudioSourceOption.INTERNAL,
    val audioQuality: AudioQualityOption = AudioQualityOption.AAC_320,
    val internalGain: Float = 1.0f,
    val micGain: Float = 1.0f,
    val fpsOption: FpsOption = FpsOption.AUTO,
    val codecPreference: CodecPreference = CodecPreference.AUTO,
    val bitrateQuality: BitrateQuality = BitrateQuality.ADAPTIVE,
    val framePacingMode: FramePacingMode = FramePacingMode.ZERO_COPY_VFR,
    val gpuSharpnessBoost: Boolean = false,
    val countdown: CountdownOption = CountdownOption.THREE_SEC,
    val autoMinimizeOnStart: Boolean = true
) {
    /** In Audio-Only mode, Silent is never valid — default cleanly to Internal Audio. */
    val effectiveAudioSource: AudioSourceOption
        get() = if (captureMode == CaptureMode.AUDIO_ONLY && audioSource == AudioSourceOption.MUTE) {
            AudioSourceOption.INTERNAL
        } else {
            audioSource
        }

    /** MP4 video container uses AAC-LC; Lossless PCM WAV is exclusive to Audio-Only Studio mode. */
    val effectiveAudioQuality: AudioQualityOption
        get() = if (captureMode == CaptureMode.SCREEN_VIDEO && audioQuality.isLosslessWav) {
            AudioQualityOption.AAC_320
        } else {
            audioQuality
        }

    val requiresMediaProjection: Boolean
        get() = captureMode == CaptureMode.SCREEN_VIDEO || effectiveAudioSource.capturesInternal

    fun withPreset(preset: StudioPreset): RecordingSettings = when (preset) {
        StudioPreset.PRO_120 -> copy(
            captureMode = CaptureMode.SCREEN_VIDEO,
            resolution = ResolutionOption.NATIVE_FULL,
            fpsOption = FpsOption.FPS_120,
            codecPreference = CodecPreference.AUTO,
            bitrateQuality = BitrateQuality.ADAPTIVE,
            framePacingMode = FramePacingMode.ZERO_COPY_VFR,
            gpuSharpnessBoost = false,
            audioSource = AudioSourceOption.INTERNAL,
            audioQuality = AudioQualityOption.AAC_320
        )
        StudioPreset.CINEMA_MASTER -> copy(
            captureMode = CaptureMode.SCREEN_VIDEO,
            resolution = ResolutionOption.NATIVE_FULL,
            fpsOption = FpsOption.FPS_60,
            codecPreference = CodecPreference.HEVC_H265,
            bitrateQuality = BitrateQuality.STUDIO,
            framePacingMode = FramePacingMode.CFR_SYNC_LOCK,
            gpuSharpnessBoost = true,
            audioSource = AudioSourceOption.INTERNAL,
            audioQuality = AudioQualityOption.AAC_320
        )
        StudioPreset.CREATOR_MIX -> copy(
            captureMode = CaptureMode.SCREEN_VIDEO,
            resolution = ResolutionOption.FHD_1080,
            fpsOption = FpsOption.FPS_60,
            codecPreference = CodecPreference.AUTO,
            bitrateQuality = BitrateQuality.HIGH,
            framePacingMode = FramePacingMode.CFR_SYNC_LOCK,
            gpuSharpnessBoost = true,
            audioSource = AudioSourceOption.INTERNAL_AND_MIC,
            audioQuality = AudioQualityOption.AAC_320,
            internalGain = 0.85f,
            micGain = 1.15f
        )
        StudioPreset.LOSSLESS_AUDIO -> copy(
            captureMode = CaptureMode.AUDIO_ONLY,
            audioSource = AudioSourceOption.INTERNAL,
            audioQuality = AudioQualityOption.PCM_WAV,
            internalGain = 1.0f,
            micGain = 1.0f
        )
    }
}

@Immutable
data class ResolvedEncoderConfig(
    val codecName: String,
    val mimeType: String,
    val codecDisplayLabel: String,
    val isHardwareAccelerated: Boolean,
    val width: Int,
    val height: Int,
    val encoderWidth: Int = width,
    val encoderHeight: Int = height,
    val rotationDegrees: Int = 0,
    val isDownscaledByHardwareLimit: Boolean = false,
    val densityDpi: Int,
    val fps: Int,
    val bitrateBps: Int,
    val supportsVbr: Boolean,
    val preferredProfile: Int?,
    val preferredLevel: Int?,
    val maxSupportedWidth: Int,
    val maxSupportedHeight: Int,
    val widthAlignment: Int,
    val heightAlignment: Int
) {
    val isDirectZeroCopy: Boolean
        get() = rotationDegrees == 0
}

@Immutable
data class HardwareProfile(
    val nativeWidth: Int,
    val nativeHeight: Int,
    val densityDpi: Int,
    val currentRefreshRateHz: Int,
    val maxRefreshRateHz: Int,
    val cpuAbi: String,
    val isArm64V8a: Boolean,
    val deviceModel: String,
    val androidVersionLabel: String,
    val supportsInternalAudio: Boolean,
    val supportsHevcHw: Boolean,
    val supportsAvcHw: Boolean,
    val supportsAv1Hw: Boolean = false,
    val bestHevcCodecName: String?,
    val bestAvcCodecName: String?,
    val bestAv1CodecName: String? = null,
    val maxSupportedFpsAtNative: Int,
    val freeStorageBytes: Long,
    val isBatteryUnrestricted: Boolean,
    val is480DpiClass: Boolean = densityDpi in 420..560
)

@Immutable
sealed interface RecordingState {
    data object Idle : RecordingState
    data class Countdown(val secondsRemaining: Int, val totalSeconds: Int = secondsRemaining) : RecordingState
    data class Recording(
        val elapsedMs: Long,
        val isPaused: Boolean,
        val estimatedBytes: Long,
        val audioLevel: Float,
        val audioLevelLeft: Float = audioLevel,
        val audioLevelRight: Float = audioLevel,
        val activeWidth: Int,
        val activeHeight: Int,
        val activeFps: Int,
        val measuredFps: Int = 0,
        val liveBitrateKbps: Int = 0,
        val activeCodecLabel: String,
        val activeAudioLabel: String,
        val pipelineLabel: String = "Direct",
        val isAudioOnly: Boolean = false
    ) : RecordingState
    data object Finalizing : RecordingState
    data class Error(val message: String) : RecordingState
}

@Immutable
data class RecordedVideo(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val width: Int,
    val height: Int,
    val fps: Int = 0,
    val bitrateBps: Int = 0,
    val codecLabel: String = "",
    val mimeType: String,
    val isAudioOnly: Boolean = false
) {
    val isLosslessWav: Boolean
        get() = isAudioOnly && (
            mimeType.contains("wav", ignoreCase = true) ||
                displayName.endsWith(".wav", ignoreCase = true)
            )
}
