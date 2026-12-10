package com.example

import android.media.MediaFormat
import com.example.engine.HardwareEncoderDetector
import com.example.engine.StudioAudioCapture
import com.example.model.AudioQualityOption
import com.example.model.AudioSourceOption
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.FpsOption
import com.example.model.FramePacingMode
import com.example.model.RecordingSettings
import com.example.model.StudioPreset
import com.example.ui.Formatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OpticRecEngineUnitTest {

    @Test
    fun wavHeader_matchesStandard48kHz16BitStereoSpec() {
        val pcmBytes = 192_000L // 1 second of 48kHz * 2ch * 2bytes
        val header = StudioAudioCapture.buildWavHeader(pcmBytes)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4))
        assertEquals("WAVE", String(header, 8, 4))
        assertEquals("fmt ", String(header, 12, 4))
        assertEquals("data", String(header, 36, 4))

        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(pcmBytes.toInt() + 36, bb.getInt(4))
        assertEquals(16, bb.getInt(16)) // PCM fmt chunk size
        assertEquals(1.toShort(), bb.getShort(20)) // PCM linear format
        assertEquals(2.toShort(), bb.getShort(22)) // Stereo
        assertEquals(48_000, bb.getInt(24)) // Sample rate
        assertEquals(192_000, bb.getInt(28)) // Byte rate
        assertEquals(4.toShort(), bb.getShort(32)) // Block align
        assertEquals(16.toShort(), bb.getShort(34)) // Bits per sample
        assertEquals(pcmBytes.toInt(), bb.getInt(40)) // Data chunk length
    }

    @Test
    fun presets_configureExpectedStudioEngines() {
        val base = RecordingSettings()

        val pro120 = base.withPreset(StudioPreset.PRO_120)
        assertEquals(CaptureMode.SCREEN_VIDEO, pro120.captureMode)
        assertEquals(FpsOption.FPS_120, pro120.fpsOption)
        assertEquals(FramePacingMode.ZERO_COPY_VFR, pro120.framePacingMode)

        val cinema = base.withPreset(StudioPreset.CINEMA_MASTER)
        assertEquals(CodecPreference.HEVC_H265, cinema.codecPreference)
        assertEquals(BitrateQuality.STUDIO, cinema.bitrateQuality)
        assertEquals(FramePacingMode.CFR_SYNC_LOCK, cinema.framePacingMode)
        assertTrue(cinema.gpuSharpnessBoost)

        val creator = base.withPreset(StudioPreset.CREATOR_MIX)
        assertEquals(AudioSourceOption.INTERNAL_AND_MIC, creator.audioSource)
        assertTrue(creator.micGain > creator.internalGain)

        val wav = base.withPreset(StudioPreset.LOSSLESS_AUDIO)
        assertEquals(CaptureMode.AUDIO_ONLY, wav.captureMode)
        assertEquals(AudioQualityOption.PCM_WAV, wav.effectiveAudioQuality)
        assertTrue(wav.effectiveAudioQuality.isLosslessWav)
    }

    @Test
    fun effectiveSettings_enforceContainerAndModeInvariants() {
        val screenWithWav = RecordingSettings(
            captureMode = CaptureMode.SCREEN_VIDEO,
            audioQuality = AudioQualityOption.PCM_WAV
        )
        assertEquals(AudioQualityOption.AAC_320, screenWithWav.effectiveAudioQuality)
        assertFalse(screenWithWav.effectiveAudioQuality.isLosslessWav)

        val audioOnlyMuted = RecordingSettings(
            captureMode = CaptureMode.AUDIO_ONLY,
            audioSource = AudioSourceOption.MUTE
        )
        assertEquals(AudioSourceOption.INTERNAL, audioOnlyMuted.effectiveAudioSource)
        assertTrue(audioOnlyMuted.requiresMediaProjection)

        val audioOnlyMic = RecordingSettings(
            captureMode = CaptureMode.AUDIO_ONLY,
            audioSource = AudioSourceOption.MIC
        )
        assertFalse(audioOnlyMic.requiresMediaProjection)
    }

    @Test
    fun adaptiveBitrate_scalesByCodecEfficiencyAndQualityTier() {
        val avcMaster = HardwareEncoderDetector.computeAdaptiveBitrate(
            1080, 2400, 60, MediaFormat.MIMETYPE_VIDEO_AVC, BitrateQuality.STUDIO
        )
        val hevcMaster = HardwareEncoderDetector.computeAdaptiveBitrate(
            1080, 2400, 60, MediaFormat.MIMETYPE_VIDEO_HEVC, BitrateQuality.STUDIO
        )
        val av1Master = HardwareEncoderDetector.computeAdaptiveBitrate(
            1080, 2400, 60, MediaFormat.MIMETYPE_VIDEO_AV1, BitrateQuality.STUDIO
        )
        val avcBalanced = HardwareEncoderDetector.computeAdaptiveBitrate(
            1080, 2400, 60, MediaFormat.MIMETYPE_VIDEO_AVC, BitrateQuality.STANDARD
        )
        assertTrue(av1Master < hevcMaster)
        assertTrue(hevcMaster < avcMaster)
        assertTrue(avcBalanced < avcMaster)
    }

    @Test
    fun formatters_renderConsistentTimecodesAndSizes() {
        assertEquals("01:05.5", Formatters.formatLiveTimecode(65_500L))
        assertEquals("2:05", Formatters.formatDuration(125_000L))
        assertEquals("10.0 MB", Formatters.formatFileSize(10L * 1024L * 1024L))
    }
}
