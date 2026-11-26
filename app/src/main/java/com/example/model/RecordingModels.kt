package com.example.model

import android.net.Uri

enum class FpsOption(val label: String, val targetFps: Int?) {
    AUTO("Auto", null),
    FPS_60("60 FPS", 60),
    FPS_90("90 FPS", 90)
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

enum class ResolutionOption(val label: String, val shortLabel: String) {
    NATIVE_FULL("Full Native", "Full Native"),
    FHD_1080("1080p FHD", "1080p"),
    HD_720("720p HD", "720p")
}

enum class OrientationOption(val label: String) {
    AUTO("Auto"),
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape")
}

enum class CodecPreference(val label: String, val shortLabel: String) {
    HEVC_H265("H.265 (HEVC)", "H.265 HEVC"),
    AVC_H264("H.264 (AVC)", "H.264 AVC")
}

/**
 * Distinct, encoder-aware bitrate tiers that scale cleanly below and up to the
 * hardware encoder's real bitrate ceiling so every setting produces a visible,
 * genuine difference in bitrate even at Native resolution and 90 FPS.
 */
enum class BitrateQuality(val label: String, val ceilingFraction: Double) {
    STANDARD("Standard", 0.36),
    HIGH("High", 0.58),
    ADAPTIVE("Original", 0.80),
    STUDIO("Master", 1.00)
}

enum class CountdownOption(val label: String, val seconds: Int) {
    OFF("Off", 0),
    THREE_SEC("3s", 3),
    FIVE_SEC("5s", 5)
}

data class RecordingSettings(
    val resolution: ResolutionOption = ResolutionOption.NATIVE_FULL,
    val orientation: OrientationOption = OrientationOption.AUTO,
    val audioSource: AudioSourceOption = AudioSourceOption.INTERNAL,
    val fpsOption: FpsOption = FpsOption.AUTO,
    val codecPreference: CodecPreference = CodecPreference.HEVC_H265,
    val bitrateQuality: BitrateQuality = BitrateQuality.ADAPTIVE,
    val countdown: CountdownOption = CountdownOption.THREE_SEC,
    val autoMinimizeOnStart: Boolean = true
)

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
)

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
    val bestHevcCodecName: String?,
    val bestAvcCodecName: String?,
    val maxSupportedFpsAtNative: Int,
    val freeStorageBytes: Long,
    val isBatteryUnrestricted: Boolean
)

sealed interface RecordingState {
    data object Idle : RecordingState
    data class Countdown(val secondsRemaining: Int) : RecordingState
    data class Recording(
        val elapsedMs: Long,
        val isPaused: Boolean,
        val estimatedBytes: Long,
        val audioLevel: Float,
        val activeWidth: Int,
        val activeHeight: Int,
        val activeFps: Int,
        val activeCodecLabel: String,
        val activeAudioLabel: String
    ) : RecordingState
    data object Finalizing : RecordingState
    data class Error(val message: String) : RecordingState
}

data class RecordedVideo(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val width: Int,
    val height: Int,
    val mimeType: String
)
