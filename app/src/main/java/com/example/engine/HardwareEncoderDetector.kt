package com.example.engine

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.example.engine.HardwareCodecCatalog.EncoderCandidate
import com.example.model.BitrateQuality
import com.example.model.CodecPreference
import com.example.model.FpsOption
import com.example.model.HardwareProfile
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.ResolutionOption
import com.example.model.ResolvedEncoderConfig
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-aware display & video encoder resolver for Android 15 (API 35+) ARM64-v8a.
 * Delegates codec discovery & MediaCodec probing to [HardwareCodecCatalog].
 */
object HardwareEncoderDetector {

    private data class ResolvedSurfaceSize(
        val displayW: Int,
        val displayH: Int,
        val encoderW: Int,
        val encoderH: Int,
        val rotationDegrees: Int,
        val isDownscaled: Boolean
    )

    private data class ScoredCodecChoice(
        val candidate: EncoderCandidate,
        val size: ResolvedSurfaceSize,
        val achievableFps: Int,
        val meetsDesiredFps: Boolean,
        val meets60Fps: Boolean
    ) {
        val pixelArea: Long get() = size.displayW.toLong() * size.displayH.toLong()
        val isAvc: Boolean get() = candidate.mime == MediaFormat.MIMETYPE_VIDEO_AVC
        val isDirectZeroCopy: Boolean get() = size.rotationDegrees == 0
    }

    private val resolvedConfigCache = ConcurrentHashMap<String, ResolvedEncoderConfig>()

    fun getAvailableStorageBytes(): Long = HardwareCodecCatalog.getAvailableStorageBytes()

    fun isBatteryOptimizationIgnored(context: Context): Boolean =
        HardwareCodecCatalog.isBatteryOptimizationIgnored(context)

    fun buildFastInitialProfile(context: Context): HardwareProfile =
        HardwareCodecCatalog.buildFastInitialProfile(context)

    fun detectHardwareProfile(context: Context): HardwareProfile =
        HardwareCodecCatalog.detectHardwareProfile(context)

    fun buildFastInitialConfig(context: Context): ResolvedEncoderConfig {
        val (nativeW, nativeH, densityDpi) = HardwareCodecCatalog.getNativeDisplayMetrics(context)
        val (_, maxHz) = HardwareCodecCatalog.getRefreshRates(context)
        val fps = maxHz.coerceIn(60, 120)
        val w = (nativeW and 0x7FFFFFFE).coerceAtLeast(360)
        val h = (nativeH and 0x7FFFFFFE).coerceAtLeast(360)
        return ResolvedEncoderConfig(
            codecName = "",
            mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
            codecDisplayLabel = "H.264 HW",
            isHardwareAccelerated = true,
            width = w,
            height = h,
            encoderWidth = w,
            encoderHeight = h,
            rotationDegrees = 0,
            isDownscaledByHardwareLimit = false,
            densityDpi = densityDpi,
            fps = fps,
            bitrateBps = computeAdaptiveBitrate(w, h, fps, MediaFormat.MIMETYPE_VIDEO_AVC, BitrateQuality.ADAPTIVE),
            supportsVbr = true,
            preferredProfile = null,
            preferredLevel = null,
            maxSupportedWidth = max(w, h),
            maxSupportedHeight = max(w, h),
            widthAlignment = 2,
            heightAlignment = 2
        )
    }

    fun resolveConfig(context: Context, settings: RecordingSettings): ResolvedEncoderConfig {
        val (nativeW, nativeH, densityDpi) = HardwareCodecCatalog.getNativeDisplayMetrics(context)
        val (currentHz, maxHz) = HardwareCodecCatalog.getRefreshRates(context)

        val cacheKey = buildString {
            append(nativeW).append('x').append(nativeH)
            append('|').append(densityDpi)
            append('|').append(currentHz).append('/').append(maxHz)
            append('|').append(settings.resolution.name)
            append('|').append(settings.orientation.name)
            append('|').append(settings.fpsOption.name)
            append('|').append(settings.codecPreference.name)
            append('|').append(settings.bitrateQuality.name)
        }
        resolvedConfigCache[cacheKey]?.let { return it }

        val (targetW, targetH) = computeRequestedDimensions(nativeW, nativeH, settings.resolution, settings.orientation)
        val desiredFps = when (settings.fpsOption) {
            FpsOption.AUTO -> max(currentHz, maxHz).coerceIn(60, 120)
            FpsOption.FPS_60 -> 60
            FpsOption.FPS_90 -> 90
            FpsOption.FPS_120 -> 120
        }

        val avcList = HardwareCodecCatalog.findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_AVC)
        val hevcList = HardwareCodecCatalog.findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_HEVC)
        val av1List = HardwareCodecCatalog.findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_AV1)

        val candidates: List<EncoderCandidate> = when (settings.codecPreference) {
            CodecPreference.AVC_H264 -> (avcList + hevcList + av1List).distinctBy { "${it.info.name}|${it.mime}" }
            CodecPreference.HEVC_H265 -> (hevcList + avcList + av1List).distinctBy { "${it.info.name}|${it.mime}" }
            CodecPreference.AV1 -> (av1List.filter { it.isHardware } + hevcList + avcList)
                .distinctBy { "${it.info.name}|${it.mime}" }
            CodecPreference.AUTO -> buildList {
                addAll(avcList.filter { it.isHardware })
                addAll(hevcList.filter { it.isHardware })
                addAll(av1List.filter { it.isHardware })
                addAll(avcList.filter { !it.isHardware })
                addAll(hevcList.filter { !it.isHardware })
            }.distinctBy { "${it.info.name}|${it.mime}" }
        }

        val chosenChoice = selectBestChoice(
            candidates = candidates,
            preference = settings.codecPreference,
            targetW = targetW,
            targetH = targetH,
            desiredFps = desiredFps
        )

        val resolved = if (chosenChoice != null) {
            buildResolvedConfig(chosenChoice, settings, desiredFps, densityDpi)
        } else {
            buildFallbackConfig(targetW, targetH, desiredFps, densityDpi, settings.bitrateQuality)
        }

        if (resolvedConfigCache.size > 48) resolvedConfigCache.clear()
        resolvedConfigCache[cacheKey] = resolved
        return resolved
    }

    private fun selectBestChoice(
        candidates: List<EncoderCandidate>,
        preference: CodecPreference,
        targetW: Int,
        targetH: Int,
        desiredFps: Int
    ): ScoredCodecChoice? {
        if (candidates.isEmpty()) return null
        val preferredMime = when (preference) {
            CodecPreference.AVC_H264 -> MediaFormat.MIMETYPE_VIDEO_AVC
            CodecPreference.HEVC_H265 -> MediaFormat.MIMETYPE_VIDEO_HEVC
            CodecPreference.AV1 -> MediaFormat.MIMETYPE_VIDEO_AV1
            CodecPreference.AUTO -> null
        }

        val evaluated = candidates.take(6).map { cand ->
            val size = resolveBestSurfaceSize(cand, targetW, targetH)
            val achFps = HardwareCodecCatalog.getAchievableFpsCeiling(cand.videoCaps, size.encoderW, size.encoderH)
            val meetsDesired = HardwareCodecCatalog.isAchievableFpsSupported(
                cand.videoCaps, size.encoderW, size.encoderH, desiredFps
            )
            val meets60 = HardwareCodecCatalog.isAchievableFpsSupported(
                cand.videoCaps, size.encoderW, size.encoderH, 60
            )
            ScoredCodecChoice(cand, size, achFps, meetsDesired, meets60)
        }

        return evaluated.sortedWith(
            compareByDescending<ScoredCodecChoice> { it.candidate.isHardware }
                .thenByDescending { preferredMime != null && it.candidate.mime == preferredMime }
                .thenByDescending { !it.size.isDownscaled }
                .thenByDescending { it.meetsDesiredFps }
                .thenByDescending { it.meets60Fps }
                .thenByDescending { it.pixelArea }
                .thenByDescending { it.isDirectZeroCopy }
                .thenByDescending { if (preference == CodecPreference.AUTO) it.isAvc else false }
                .thenByDescending { it.achievableFps }
        ).firstOrNull()
    }

    private fun buildResolvedConfig(
        choice: ScoredCodecChoice,
        settings: RecordingSettings,
        desiredFps: Int,
        densityDpi: Int
    ): ResolvedEncoderConfig {
        val cand = choice.candidate
        val size = choice.size
        val resolvedFps = pickSafeFps(cand.videoCaps, size.encoderW, size.encoderH, desiredFps)
        val rawBitrate = computeAdaptiveBitrate(
            width = size.displayW,
            height = size.displayH,
            fps = resolvedFps,
            mime = cand.mime,
            quality = settings.bitrateQuality
        )
        val bitrateRange = cand.videoCaps.bitrateRange
        val clampedBitrate = rawBitrate.coerceIn(
            bitrateRange.lower.coerceAtLeast(2_000_000),
            bitrateRange.upper.coerceAtLeast(10_000_000)
        )
        val supportsVbr = cand.capabilities.encoderCapabilities?.isBitrateModeSupported(
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
        ) ?: true
        val (profile, level) = HardwareCodecCatalog.pickPreferredProfileAndLevel(
            cand.mime, cand.capabilities, size.encoderW, size.encoderH
        )
        val shortCodec = when (cand.mime) {
            MediaFormat.MIMETYPE_VIDEO_AV1 -> "AV1"
            MediaFormat.MIMETYPE_VIDEO_HEVC -> "H.265"
            else -> "H.264"
        }
        val label = if (cand.isHardware) "$shortCodec HW" else "$shortCodec SW"

        return ResolvedEncoderConfig(
            codecName = cand.info.name,
            mimeType = cand.mime,
            codecDisplayLabel = label,
            isHardwareAccelerated = cand.isHardware,
            width = size.displayW,
            height = size.displayH,
            encoderWidth = size.encoderW,
            encoderHeight = size.encoderH,
            rotationDegrees = size.rotationDegrees,
            isDownscaledByHardwareLimit = size.isDownscaled,
            densityDpi = densityDpi,
            fps = resolvedFps,
            bitrateBps = clampedBitrate,
            supportsVbr = supportsVbr,
            preferredProfile = profile,
            preferredLevel = level,
            maxSupportedWidth = cand.videoCaps.supportedWidths.upper,
            maxSupportedHeight = cand.videoCaps.supportedHeights.upper,
            widthAlignment = cand.videoCaps.widthAlignment.coerceAtLeast(2),
            heightAlignment = cand.videoCaps.heightAlignment.coerceAtLeast(2)
        )
    }

    private fun resolveBestSurfaceSize(
        candidate: EncoderCandidate,
        requestedW: Int,
        requestedH: Int
    ): ResolvedSurfaceSize {
        val caps = candidate.videoCaps
        val alignW = caps.widthAlignment.coerceAtLeast(2)
        val alignH = caps.heightAlignment.coerceAtLeast(2)
        val exactW = (requestedW and 0x7FFFFFFE).coerceAtLeast(16)
        val exactH = (requestedH and 0x7FFFFFFE).coerceAtLeast(16)

        // 1. Direct 0° native match (XML-verified first -> 0 HAL probe overhead)
        findAlignedDirectMatch(caps, exactW, exactH, alignW, alignH)?.let { (w, h) ->
            return ResolvedSurfaceSize(w, h, w, h, rotationDegrees = 0, isDownscaled = false)
        }

        // 2. Rotated 90° native match (for portrait screens on landscape-oriented VPUs)
        if (exactH > exactW) {
            findAlignedDirectMatch(caps, exactH, exactW, alignW, alignH)?.let { (encW, encH) ->
                return ResolvedSurfaceSize(
                    displayW = encH,
                    displayH = encW,
                    encoderW = encW,
                    encoderH = encH,
                    rotationDegrees = 90,
                    isDownscaled = false
                )
            }
        }

        // 3. Direct MediaCodec.configure() hardware probe for undocumented aspect ratios (e.g. 1080x2400)
        if (HardwareCodecCatalog.canCodecConfigureSize(candidate, exactW, exactH)) {
            return ResolvedSurfaceSize(exactW, exactH, exactW, exactH, rotationDegrees = 0, isDownscaled = false)
        }
        if (exactH > exactW && HardwareCodecCatalog.canCodecConfigureSize(candidate, exactH, exactW)) {
            return ResolvedSurfaceSize(
                displayW = exactW,
                displayH = exactH,
                encoderW = exactH,
                encoderH = exactW,
                rotationDegrees = 90,
                isDownscaled = false
            )
        }

        // 4. Aspect-ratio-preserving hardware ceiling downscale
        val maxW = caps.supportedWidths.upper.coerceAtLeast(320)
        val maxH = caps.supportedHeights.upper.coerceAtLeast(320)
        val directScale = min(maxW.toDouble() / exactW, maxH.toDouble() / exactH).coerceAtMost(1.0)
        val scaledW = alignFloor((exactW * directScale).roundToInt(), alignW).coerceAtLeast(alignW)
        val scaledH = alignFloor((exactH * directScale).roundToInt(), alignH).coerceAtLeast(alignH)
        val directFits = caps.isSizeSupported(scaledW, scaledH)

        if (exactH > exactW) {
            val rotScale = min(maxW.toDouble() / exactH, maxH.toDouble() / exactW).coerceAtMost(1.0)
            val rotEncW = alignFloor((exactH * rotScale).roundToInt(), alignW).coerceAtLeast(alignW)
            val rotEncH = alignFloor((exactW * rotScale).roundToInt(), alignH).coerceAtLeast(alignH)
            if (caps.isSizeSupported(rotEncW, rotEncH) &&
                rotEncW.toLong() * rotEncH.toLong() > scaledW.toLong() * scaledH.toLong()
            ) {
                return ResolvedSurfaceSize(
                    displayW = rotEncH,
                    displayH = rotEncW,
                    encoderW = rotEncW,
                    encoderH = rotEncH,
                    rotationDegrees = 90,
                    isDownscaled = true
                )
            }
        }

        if (directFits) {
            return ResolvedSurfaceSize(scaledW, scaledH, scaledW, scaledH, rotationDegrees = 0, isDownscaled = true)
        }

        val fallbackW = alignFloor(min(exactW, 1080), alignW).coerceAtLeast(320)
        val fallbackH = alignFloor((fallbackW.toDouble() * exactH / exactW).roundToInt(), alignH).coerceAtLeast(320)
        return ResolvedSurfaceSize(fallbackW, fallbackH, fallbackW, fallbackH, rotationDegrees = 0, isDownscaled = true)
    }

    private fun findAlignedDirectMatch(
        caps: MediaCodecInfo.VideoCapabilities,
        targetW: Int,
        targetH: Int,
        alignW: Int,
        alignH: Int
    ): Pair<Int, Int>? {
        val wCandidates = listOf(targetW, alignFloor(targetW, alignW), alignCeil(targetW, alignW))
            .filter { it >= 16 }.distinct()
        val hCandidates = listOf(targetH, alignFloor(targetH, alignH), alignCeil(targetH, alignH))
            .filter { it >= 16 }.distinct()

        for (w in wCandidates) {
            for (h in hCandidates) {
                if (abs(w - targetW) <= max(alignW, 16) &&
                    abs(h - targetH) <= max(alignH, 16) &&
                    caps.isSizeSupported(w, h)
                ) {
                    return w to h
                }
            }
        }
        return null
    }

    private fun pickSafeFps(
        caps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int,
        desiredFps: Int
    ): Int {
        val ladder = listOf(desiredFps, 120, 90, 60, 30)
            .filter { it <= desiredFps }
            .distinct()
        for (fps in ladder) {
            if (HardwareCodecCatalog.isAchievableFpsSupported(caps, w, h, fps)) return fps
        }
        return HardwareCodecCatalog.getAchievableFpsCeiling(caps, w, h).coerceAtMost(desiredFps).coerceAtLeast(30)
    }

    private fun computeRequestedDimensions(
        nativeW: Int,
        nativeH: Int,
        resolution: ResolutionOption,
        orientation: OrientationOption
    ): Pair<Int, Int> {
        val baseW: Int
        val baseH: Int
        when (orientation) {
            OrientationOption.AUTO -> {
                baseW = nativeW; baseH = nativeH
            }
            OrientationOption.PORTRAIT -> {
                baseW = min(nativeW, nativeH); baseH = max(nativeW, nativeH)
            }
            OrientationOption.LANDSCAPE -> {
                baseW = max(nativeW, nativeH); baseH = min(nativeW, nativeH)
            }
        }
        val shortEdge = min(baseW, baseH).coerceAtLeast(1)
        val targetShort = when (resolution) {
            ResolutionOption.NATIVE_FULL -> shortEdge
            ResolutionOption.FHD_1080 -> min(shortEdge, 1080)
            ResolutionOption.HD_720 -> min(shortEdge, 720)
            ResolutionOption.SD_540 -> min(shortEdge, 540)
        }
        if (targetShort >= shortEdge) return baseW to baseH
        val scale = targetShort.toDouble() / shortEdge.toDouble()
        return ((baseW * scale).roundToInt() and 0x7FFFFFFE) to ((baseH * scale).roundToInt() and 0x7FFFFFFE)
    }

    internal fun computeAdaptiveBitrate(
        width: Int,
        height: Int,
        fps: Int,
        mime: String,
        quality: BitrateQuality
    ): Int {
        val pixels = width.toDouble() * height.toDouble()
        val refPixels = 1080.0 * 2400.0
        val resFactor = (pixels / refPixels).coerceIn(0.28, 2.2)
        val fpsFactor = when {
            fps >= 110 -> 1.48
            fps >= 85 -> 1.24
            fps >= 55 -> 1.0
            else -> 0.68
        }
        val codecEfficiency = when (mime) {
            MediaFormat.MIMETYPE_VIDEO_AV1 -> 0.68
            MediaFormat.MIMETYPE_VIDEO_HEVC -> 0.78
            else -> 1.0
        }
        val masterBps = 28_000_000.0 * resFactor * fpsFactor * codecEfficiency
        val scaled = (masterBps * quality.ceilingFraction).roundToInt()
        return scaled.coerceIn(4_000_000, 60_000_000)
    }

    private fun buildFallbackConfig(
        targetW: Int,
        targetH: Int,
        fps: Int,
        densityDpi: Int,
        quality: BitrateQuality
    ): ResolvedEncoderConfig {
        val w = (targetW and 0x7FFFFFFE).coerceAtLeast(360)
        val h = (targetH and 0x7FFFFFFE).coerceAtLeast(360)
        return ResolvedEncoderConfig(
            codecName = "",
            mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
            codecDisplayLabel = "H.264",
            isHardwareAccelerated = false,
            width = w,
            height = h,
            encoderWidth = w,
            encoderHeight = h,
            rotationDegrees = 0,
            isDownscaledByHardwareLimit = false,
            densityDpi = densityDpi,
            fps = fps.coerceAtMost(60),
            bitrateBps = computeAdaptiveBitrate(w, h, fps.coerceAtMost(60), MediaFormat.MIMETYPE_VIDEO_AVC, quality),
            supportsVbr = true,
            preferredProfile = null,
            preferredLevel = null,
            maxSupportedWidth = max(w, h),
            maxSupportedHeight = max(w, h),
            widthAlignment = 2,
            heightAlignment = 2
        )
    }

    private fun alignFloor(value: Int, align: Int): Int {
        val step = align.coerceAtLeast(2)
        return (value / step) * step
    }

    private fun alignCeil(value: Int, align: Int): Int {
        val step = align.coerceAtLeast(2)
        return ((value + step - 1) / step) * step
    }
}
