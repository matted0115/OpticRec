package com.example.engine

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.view.Display
import android.view.WindowManager
import com.example.model.BitrateQuality
import com.example.model.CodecPreference
import com.example.model.FpsOption
import com.example.model.HardwareProfile
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.ResolutionOption
import com.example.model.ResolvedEncoderConfig
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Probes exact 1:1 native display metrics (Android 15 maximumWindowMetrics, 480 DPI),
 * panel refresh rates, arm64-v8a CPU architecture, battery optimization state, and
 * hardware H.265 (HEVC) encoders with exact pixel-for-pixel dimension alignment.
 */
object HardwareEncoderDetector {

    private data class EncoderCandidate(
        val info: MediaCodecInfo,
        val mime: String,
        val capabilities: MediaCodecInfo.CodecCapabilities,
        val videoCaps: MediaCodecInfo.VideoCapabilities,
        val isHardware: Boolean,
        val isVendor: Boolean
    )

    fun getAvailableStorageBytes(): Long {
        return runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes
        }.getOrDefault(0L)
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    fun detectHardwareProfile(context: Context): HardwareProfile {
        val (nativeW, nativeH, densityDpi) = getNativeDisplayMetrics(context)
        val (currentHz, maxHz) = getRefreshRates(context)

        val hevcCandidates = findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_HEVC)
        val avcCandidates = findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_AVC)

        val bestHevc = hevcCandidates.firstOrNull()
        val bestAvc = avcCandidates.firstOrNull()

        val bestPrimary = bestHevc?.takeIf { it.isHardware }
            ?: bestAvc?.takeIf { it.isHardware }
            ?: bestHevc
            ?: bestAvc

        val maxFps = bestPrimary?.let { candidate ->
            val aligned = alignDimensionsExact(nativeW, nativeH, candidate.videoCaps)
            runCatching {
                candidate.videoCaps
                    .getSupportedFrameRatesFor(aligned.first, aligned.second)
                    .upper
                    .toInt()
                    .coerceIn(30, 120)
            }.getOrDefault(60)
        } ?: 60

        val isArm64 = Build.SUPPORTED_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) }
        val primaryAbi = if (isArm64) "arm64-v8a" else (Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a")
        val androidLabel = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val model = listOfNotNull(
            Build.MANUFACTURER?.replaceFirstChar { it.uppercase() },
            Build.MODEL
        ).distinct().joinToString(" ")

        return HardwareProfile(
            nativeWidth = nativeW,
            nativeHeight = nativeH,
            densityDpi = densityDpi,
            currentRefreshRateHz = currentHz,
            maxRefreshRateHz = maxHz,
            cpuAbi = primaryAbi,
            isArm64V8a = isArm64,
            deviceModel = model,
            androidVersionLabel = androidLabel,
            supportsInternalAudio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            supportsHevcHw = bestHevc?.isHardware == true,
            supportsAvcHw = bestAvc?.isHardware == true,
            bestHevcCodecName = bestHevc?.info?.name,
            bestAvcCodecName = bestAvc?.info?.name,
            maxSupportedFpsAtNative = maxFps,
            freeStorageBytes = getAvailableStorageBytes(),
            isBatteryUnrestricted = isBatteryOptimizationIgnored(context)
        )
    }

    fun resolveConfig(
        context: Context,
        settings: RecordingSettings
    ): ResolvedEncoderConfig {
        val (nativeW, nativeH, densityDpi) = getNativeDisplayMetrics(context)
        val (currentHz, _) = getRefreshRates(context)

        val (orientedW, orientedH) = applyOrientationLock(
            width = nativeW,
            height = nativeH,
            orientation = settings.orientation
        )

        val (targetRawW, targetRawH) = computeTargetDimensions(
            nativeWidth = orientedW,
            nativeHeight = orientedH,
            option = settings.resolution
        )

        val desiredFps = when (settings.fpsOption) {
            FpsOption.AUTO -> when {
                currentHz >= 90 -> 90
                currentHz >= 60 -> 60
                else -> currentHz.coerceIn(30, 60)
            }
            FpsOption.FPS_60 -> 60
            FpsOption.FPS_90 -> 90
        }

        val orderedMimes = when (settings.codecPreference) {
            CodecPreference.HEVC_H265,
            CodecPreference.AUTO_BEST -> listOf(
                MediaFormat.MIMETYPE_VIDEO_HEVC,
                MediaFormat.MIMETYPE_VIDEO_AVC
            )
            CodecPreference.AVC_H264 -> listOf(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                MediaFormat.MIMETYPE_VIDEO_HEVC
            )
        }

        val allCandidates = orderedMimes.flatMap { mime -> findVideoEncoders(mime) }

        val chosen = selectBestCandidate(
            candidates = allCandidates,
            rawW = targetRawW,
            rawH = targetRawH,
            desiredFps = desiredFps,
            strictHevcFirst = settings.codecPreference == CodecPreference.HEVC_H265
        )

        if (chosen != null) {
            val (alignedW, alignedH) = alignDimensionsExact(targetRawW, targetRawH, chosen.videoCaps)
            val safeFps = resolveSupportedFps(chosen.videoCaps, alignedW, alignedH, desiredFps)
            val bitrate = calculateMasteringBitrate(
                width = alignedW,
                height = alignedH,
                fps = safeFps,
                mime = chosen.mime,
                quality = settings.bitrateQuality,
                videoCaps = chosen.videoCaps
            )
            val encCaps = chosen.capabilities.encoderCapabilities
            val supportsVbr = encCaps?.isBitrateModeSupported(
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            ) == true
            val maxComplexity = encCaps?.complexityRange?.upper

            val profile = pickPreferredProfile(chosen.mime, chosen.capabilities)
            val shortCodec = if (chosen.mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265" else "H.264"
            val accelTag = if (chosen.isHardware) "HW" else "SW"

            return ResolvedEncoderConfig(
                codecName = chosen.info.name,
                mimeType = chosen.mime,
                codecDisplayLabel = "$shortCodec $accelTag",
                isHardwareAccelerated = chosen.isHardware,
                width = alignedW,
                height = alignedH,
                densityDpi = densityDpi,
                fps = safeFps,
                bitrateBps = bitrate,
                supportsVbr = supportsVbr,
                preferredProfile = profile,
                maxComplexity = maxComplexity
            )
        }

        val fallbackW = max(320, (targetRawW / 2) * 2)
        val fallbackH = max(320, (targetRawH / 2) * 2)
        return ResolvedEncoderConfig(
            codecName = "",
            mimeType = MediaFormat.MIMETYPE_VIDEO_HEVC,
            codecDisplayLabel = "H.265",
            isHardwareAccelerated = false,
            width = fallbackW,
            height = fallbackH,
            densityDpi = densityDpi,
            fps = desiredFps.coerceIn(30, 60),
            bitrateBps = 32_000_000,
            supportsVbr = false,
            preferredProfile = null,
            maxComplexity = null
        )
    }

    private fun applyOrientationLock(
        width: Int,
        height: Int,
        orientation: OrientationOption
    ): Pair<Int, Int> {
        val shortEdge = min(width, height)
        val longEdge = max(width, height)
        return when (orientation) {
            OrientationOption.AUTO -> width to height
            OrientationOption.PORTRAIT -> shortEdge to longEdge
            OrientationOption.LANDSCAPE -> longEdge to shortEdge
        }
    }

    private fun selectBestCandidate(
        candidates: List<EncoderCandidate>,
        rawW: Int,
        rawH: Int,
        desiredFps: Int,
        strictHevcFirst: Boolean
    ): EncoderCandidate? {
        if (candidates.isEmpty()) return null

        if (strictHevcFirst) {
            val hevcHwExact = candidates.firstOrNull { c ->
                c.mime == MediaFormat.MIMETYPE_VIDEO_HEVC && c.isHardware && run {
                    val (w, h) = alignDimensionsExact(rawW, rawH, c.videoCaps)
                    c.videoCaps.areSizeAndRateSupported(w, h, desiredFps.toDouble())
                }
            }
            if (hevcHwExact != null) return hevcHwExact

            val hevcHwAny = candidates.firstOrNull {
                it.mime == MediaFormat.MIMETYPE_VIDEO_HEVC && it.isHardware
            }
            if (hevcHwAny != null) return hevcHwAny
        }

        val exactHw = candidates.firstOrNull { c ->
            if (!c.isHardware) return@firstOrNull false
            val (w, h) = alignDimensionsExact(rawW, rawH, c.videoCaps)
            c.videoCaps.areSizeAndRateSupported(w, h, desiredFps.toDouble())
        }
        if (exactHw != null) return exactHw

        val sizeHw = candidates.firstOrNull { c ->
            if (!c.isHardware) return@firstOrNull false
            val (w, h) = alignDimensionsExact(rawW, rawH, c.videoCaps)
            c.videoCaps.isSizeSupported(w, h)
        }
        if (sizeHw != null) return sizeHw

        val anyHw = candidates.firstOrNull { it.isHardware }
        if (anyHw != null) return anyHw

        return candidates.firstOrNull()
    }

    private fun findVideoEncoders(mime: String): List<EncoderCandidate> {
        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val results = mutableListOf<EncoderCandidate>()

        for (info in codecList.codecInfos) {
            if (!info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue

            val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: continue
            val videoCaps = caps.videoCapabilities ?: continue

            val supportsSurface = caps.colorFormats.any {
                it == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            }
            if (!supportsSurface) continue

            val isHw = isHardwareCodec(info)
            val isVendor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isVendor
            } else {
                !info.name.startsWith("OMX.google.", ignoreCase = true) &&
                    !info.name.startsWith("c2.android.", ignoreCase = true)
            }

            results += EncoderCandidate(
                info = info,
                mime = mime,
                capabilities = caps,
                videoCaps = videoCaps,
                isHardware = isHw,
                isVendor = isVendor
            )
        }

        // Prioritize Hardware + Vendor Codec2 (c2.qti / c2.sec / c2.exynos / c2.mtk)
        return results.sortedWith(
            compareByDescending<EncoderCandidate> { it.isHardware }
                .thenByDescending { it.isVendor }
                .thenByDescending { it.info.name.startsWith("c2.", ignoreCase = true) }
        )
    }

    private fun isHardwareCodec(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            val lower = info.name.lowercase()
            !lower.startsWith("omx.google.") &&
                !lower.startsWith("c2.android.") &&
                !lower.contains(".sw.")
        }
    }

    /**
     * Preserves EXACT 1:1 native screen pixel dimensions (e.g., exact 1080x2400 on 480 DPI One UI 7)
     * whenever supported by the hardware encoder's real widthAlignment/heightAlignment, avoiding
     * any 16px-rounding horizontal resampling blur on crisp UI typography.
     */
    private fun alignDimensionsExact(
        rawW: Int,
        rawH: Int,
        videoCaps: MediaCodecInfo.VideoCapabilities
    ): Pair<Int, Int> {
        val wAlign = max(2, videoCaps.widthAlignment)
        val hAlign = max(2, videoCaps.heightAlignment)

        // 1. Exact 1:1 native screen pixels (zero scaling / zero blur!)
        if (rawW % wAlign == 0 && rawH % hAlign == 0 && videoCaps.isSizeSupported(rawW, rawH)) {
            return rawW to rawH
        }

        // 2. Nearest codec-aligned dimensions (minimal delta, typically 0-2px)
        val directW = max(wAlign, ((rawW + wAlign / 2) / wAlign) * wAlign)
        val directH = max(hAlign, ((rawH + hAlign / 2) / hAlign) * hAlign)
        if (videoCaps.isSizeSupported(directW, directH)) {
            return directW to directH
        }

        val floorW = max(wAlign, (rawW / wAlign) * wAlign)
        val floorH = max(hAlign, (rawH / hAlign) * hAlign)
        if (videoCaps.isSizeSupported(floorW, floorH)) {
            return floorW to floorH
        }

        // 3. Only scale down if dimensions truly exceed the encoder hardware ceiling
        val maxSupportedW = videoCaps.supportedWidths.upper
        val maxSupportedH = videoCaps.supportedHeights.upper
        val minSupportedW = videoCaps.supportedWidths.lower
        val minSupportedH = videoCaps.supportedHeights.lower

        var targetW = rawW
        var targetH = rawH

        if (targetW > maxSupportedW || targetH > maxSupportedH) {
            val scaleW = maxSupportedW.toDouble() / targetW.toDouble()
            val scaleH = maxSupportedH.toDouble() / targetH.toDouble()
            val scale = min(scaleW, scaleH)
            targetW = (targetW * scale).toInt()
            targetH = (targetH * scale).toInt()
        }

        var alignedW = ((targetW / wAlign) * wAlign).coerceIn(minSupportedW, maxSupportedW)
        var alignedH = ((targetH / hAlign) * hAlign).coerceIn(minSupportedH, maxSupportedH)
        alignedW = max(wAlign, (alignedW / wAlign) * wAlign)
        alignedH = max(hAlign, (alignedH / hAlign) * hAlign)

        if (!videoCaps.isSizeSupported(alignedW, alignedH)) {
            runCatching {
                val hRange = videoCaps.getSupportedHeightsFor(alignedW)
                alignedH = alignedH.coerceIn(hRange.lower, hRange.upper)
                alignedH = max(hAlign, (alignedH / hAlign) * hAlign)
            }
        }

        return alignedW to alignedH
    }

    private fun resolveSupportedFps(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        width: Int,
        height: Int,
        desiredFps: Int
    ): Int {
        if (videoCaps.areSizeAndRateSupported(width, height, desiredFps.toDouble())) {
            return desiredFps
        }
        return runCatching {
            val range = videoCaps.getSupportedFrameRatesFor(width, height)
            desiredFps.toDouble().coerceIn(range.lower, range.upper).roundToInt().coerceAtLeast(30)
        }.getOrElse {
            desiredFps.coerceIn(30, 60)
        }
    }

    /**
     * Mastering-grade transparent bitrates so recorded UI typography, fine lines, gradients,
     * and 90 FPS gameplay look indistinguishable from the live AMOLED display.
     */
    private fun calculateMasteringBitrate(
        width: Int,
        height: Int,
        fps: Int,
        mime: String,
        quality: BitrateQuality,
        videoCaps: MediaCodecInfo.VideoCapabilities
    ): Int {
        val baseBpp = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.22 else 0.30
        val pixelsPerSecond = width.toDouble() * height.toDouble() * fps.toDouble()
        val rawBps = (pixelsPerSecond * baseBpp * quality.bppMultiplier).toLong()

        val clampedSensible = rawBps.coerceIn(14_000_000L, 85_000_000L).toInt()
        val codecRange = videoCaps.bitrateRange
        return clampedSensible.coerceIn(codecRange.lower, codecRange.upper)
    }

    private fun pickPreferredProfile(
        mime: String,
        caps: MediaCodecInfo.CodecCapabilities
    ): Int? {
        val levels = caps.profileLevels ?: return null
        return if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
            levels.firstOrNull {
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
            }?.profile
        } else if (mime == MediaFormat.MIMETYPE_VIDEO_AVC) {
            levels.firstOrNull {
                it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
            }?.profile
        } else {
            null
        }
    }

    private fun computeTargetDimensions(
        nativeWidth: Int,
        nativeHeight: Int,
        option: ResolutionOption
    ): Pair<Int, Int> {
        if (option == ResolutionOption.NATIVE_FULL) {
            return nativeWidth to nativeHeight
        }
        val targetShortEdge = when (option) {
            ResolutionOption.FHD_1080 -> 1080
            ResolutionOption.HD_720 -> 720
            ResolutionOption.NATIVE_FULL -> min(nativeWidth, nativeHeight)
        }
        val currentShort = min(nativeWidth, nativeHeight)
        if (currentShort <= targetShortEdge) {
            return nativeWidth to nativeHeight
        }
        val scale = targetShortEdge.toDouble() / currentShort.toDouble()
        return (nativeWidth * scale).roundToInt() to (nativeHeight * scale).roundToInt()
    }

    private fun getNativeDisplayMetrics(context: Context): Triple<Int, Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val densityDpi = context.resources.displayMetrics.densityDpi

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), densityDpi)
        } else {
            @Suppress("DEPRECATION")
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        }
    }

    private fun getRefreshRates(context: Context): Pair<Int, Int> {
        val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display }.getOrNull()
                ?: (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).let {
                    @Suppress("DEPRECATION")
                    it.defaultDisplay
                }
        } else {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        }

        val currentHz = display?.mode?.refreshRate?.roundToInt()?.coerceAtLeast(60) ?: 60
        val maxHz = display?.supportedModes
            ?.maxOfOrNull { it.refreshRate.roundToInt() }
            ?.coerceAtLeast(currentHz)
            ?: currentHz

        return currentHz to maxHz
    }
}
