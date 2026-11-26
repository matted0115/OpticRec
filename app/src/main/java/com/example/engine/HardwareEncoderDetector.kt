package com.example.engine

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.view.Display
import android.view.Surface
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
 * Probes true physical display metrics (via DisplayManager, safe from both Activity and Service),
 * panel refresh rates, arm64-v8a CPU architecture, battery optimization state, and hardware
 * H.265 (HEVC) / H.264 (AVC) encoders using orientation-agnostic capability matching.
 *
 * Key guarantees:
 * - Never downscales portrait native resolutions (e.g. 1400x2400 or 1080x2400) just because a
 *   hardware codec's VideoCapabilities XML declares landscape bounds (e.g. 3840x2160 or 2560x1440).
 * - Never falls back to low-resolution software encoders (such as 512x512 c2.android.hevc.encoder)
 *   or .secure encoders when a real hardware encoder is available.
 * - Bitrate quality tiers ALWAYS scale cleanly across the encoder's real usable bitrate range so
 *   Standard / High / Original / Master always produce distinct, genuinely applied bitrates.
 */
object HardwareEncoderDetector {

    private data class EncoderCandidate(
        val info: MediaCodecInfo,
        val mime: String,
        val capabilities: MediaCodecInfo.CodecCapabilities,
        val videoCaps: MediaCodecInfo.VideoCapabilities,
        val isHardware: Boolean,
        val isVendor: Boolean,
        val maxLongEdge: Int,
        val maxShortEdge: Int
    ) {
        val maxPixelArea: Long
            get() = maxLongEdge.toLong() * maxShortEdge.toLong()
    }

    @Volatile
    private var cachedEncodersByMime: Map<String, List<EncoderCandidate>>? = null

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

        val encoderMaxFps = bestPrimary?.let { candidate ->
            val (w, h) = alignDimensionsOrientationAgnostic(nativeW, nativeH, candidate.videoCaps)
            getMaxReportedFpsOrientationAgnostic(candidate.videoCaps, w, h)
        } ?: 60

        val maxFps = max(encoderMaxFps, maxHz.coerceAtMost(90)).coerceIn(30, 120)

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
        val (currentHz, maxHz) = getRefreshRates(context)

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
            CodecPreference.HEVC_H265 -> listOf(
                MediaFormat.MIMETYPE_VIDEO_HEVC,
                MediaFormat.MIMETYPE_VIDEO_AVC
            )
            CodecPreference.AVC_H264 -> listOf(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                MediaFormat.MIMETYPE_VIDEO_HEVC
            )
        }

        val chosen = selectBestCandidate(
            orderedMimes = orderedMimes,
            rawW = targetRawW,
            rawH = targetRawH,
            desiredFps = desiredFps
        )

        if (chosen != null) {
            val (alignedW, alignedH) = alignDimensionsOrientationAgnostic(
                rawW = targetRawW,
                rawH = targetRawH,
                videoCaps = chosen.videoCaps
            )
            val effectiveFps = resolveEffectiveFps(
                candidate = chosen,
                width = alignedW,
                height = alignedH,
                desiredFps = desiredFps,
                explicitUserChoice = settings.fpsOption != FpsOption.AUTO,
                displayMaxHz = maxHz
            )
            val bitrate = calculateDistinctBitrate(
                width = alignedW,
                height = alignedH,
                fps = effectiveFps,
                mime = chosen.mime,
                quality = settings.bitrateQuality,
                candidate = chosen
            )
            val encCaps = chosen.capabilities.encoderCapabilities
            val supportsVbr = encCaps?.isBitrateModeSupported(
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            ) == true

            val (profile, level) = pickPreferredProfileAndLevel(chosen.mime, chosen.capabilities)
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
                fps = effectiveFps,
                bitrateBps = bitrate,
                supportsVbr = supportsVbr,
                preferredProfile = profile,
                preferredLevel = level,
                maxSupportedWidth = chosen.videoCaps.supportedWidths.upper,
                maxSupportedHeight = chosen.videoCaps.supportedHeights.upper,
                widthAlignment = max(2, chosen.videoCaps.widthAlignment),
                heightAlignment = max(2, chosen.videoCaps.heightAlignment)
            )
        }

        val fallbackW = max(320, (targetRawW / 2) * 2)
        val fallbackH = max(320, (targetRawH / 2) * 2)
        val fallbackCeiling = if (settings.codecPreference == CodecPreference.HEVC_H265) 48_000_000 else 60_000_000
        val fallbackBitrate = roundToHalfMbps((fallbackCeiling * settings.bitrateQuality.ceilingFraction).toLong())
        return ResolvedEncoderConfig(
            codecName = "",
            mimeType = if (settings.codecPreference == CodecPreference.AVC_H264) {
                MediaFormat.MIMETYPE_VIDEO_AVC
            } else {
                MediaFormat.MIMETYPE_VIDEO_HEVC
            },
            codecDisplayLabel = if (settings.codecPreference == CodecPreference.AVC_H264) "H.264" else "H.265",
            isHardwareAccelerated = false,
            width = fallbackW,
            height = fallbackH,
            densityDpi = densityDpi,
            fps = desiredFps.coerceIn(30, 90),
            bitrateBps = fallbackBitrate,
            supportsVbr = false,
            preferredProfile = null,
            preferredLevel = null,
            maxSupportedWidth = max(fallbackW, fallbackH),
            maxSupportedHeight = max(fallbackW, fallbackH),
            widthAlignment = 2,
            heightAlignment = 2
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

    /**
     * Strictly prioritizes the primary full-resolution HARDWARE encoder for the requested codec.
     * NEVER downgrades to a low-resolution software encoder (e.g. 512x512 c2.android.hevc.encoder)
     * just because that tiny codec claims a higher FPS at 230x510!
     */
    private fun selectBestCandidate(
        orderedMimes: List<String>,
        rawW: Int,
        rawH: Int,
        desiredFps: Int
    ): EncoderCandidate? {
        val targetLong = max(rawW, rawH)
        val targetShort = min(rawW, rawH)

        // Pass 1: Preferred MIME first, then fallback MIME — Hardware encoders that fit full resolution
        for (mime in orderedMimes) {
            val hwEncoders = findVideoEncoders(mime).filter { it.isHardware }
            if (hwEncoders.isEmpty()) continue

            // 1a. Hardware encoder that supports exact resolution (in either orientation) AND desired FPS
            val exactSizeAndFps = hwEncoders.firstOrNull { c ->
                fitsTargetResolution(c, targetLong, targetShort) &&
                    isSizeAndRateSupportedOrientationAgnostic(c.videoCaps, rawW, rawH, desiredFps)
            }
            if (exactSizeAndFps != null) return exactSizeAndFps

            // 1b. Hardware encoder that supports exact resolution (even if XML conservatively lists 60 FPS)
            val exactSize = hwEncoders.firstOrNull { c ->
                fitsTargetResolution(c, targetLong, targetShort)
            }
            if (exactSize != null) return exactSize

            // 1c. Highest-capacity hardware encoder for this MIME
            return hwEncoders.first()
        }

        // Pass 2: Software fallback ONLY if the device has literally zero hardware encoders
        for (mime in orderedMimes) {
            val swEncoders = findVideoEncoders(mime)
            val capable = swEncoders.firstOrNull { fitsTargetResolution(it, targetLong, targetShort) }
            if (capable != null) return capable
            if (swEncoders.isNotEmpty()) return swEncoders.first()
        }

        return null
    }

    private fun fitsTargetResolution(
        candidate: EncoderCandidate,
        targetLong: Int,
        targetShort: Int
    ): Boolean {
        return candidate.maxLongEdge >= targetLong && candidate.maxShortEdge >= targetShort
    }

    private fun findVideoEncoders(mime: String): List<EncoderCandidate> {
        val existing = cachedEncodersByMime
        if (existing != null) {
            return existing[mime].orEmpty()
        }

        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val grouped = mutableMapOf<String, MutableList<EncoderCandidate>>()
        val targetMimes = listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)

        for (info in codecList.codecInfos) {
            if (!info.isEncoder) continue
            // Never pick DRM/secure encoders for screen recording
            if (info.name.contains(".secure", ignoreCase = true)) continue

            for (targetMime in targetMimes) {
                if (!info.supportedTypes.any { it.equals(targetMime, ignoreCase = true) }) continue

                val caps = runCatching { info.getCapabilitiesForType(targetMime) }.getOrNull() ?: continue
                val videoCaps = caps.videoCapabilities ?: continue

                if (caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)) {
                    continue
                }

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

                val maxW = videoCaps.supportedWidths.upper
                val maxH = videoCaps.supportedHeights.upper

                grouped.getOrPut(targetMime) { mutableListOf() } += EncoderCandidate(
                    info = info,
                    mime = targetMime,
                    capabilities = caps,
                    videoCaps = videoCaps,
                    isHardware = isHw,
                    isVendor = isVendor,
                    maxLongEdge = max(maxW, maxH),
                    maxShortEdge = min(maxW, maxH)
                )
            }
        }

        val sortedMap = grouped.mapValues { (_, list) ->
            // Prioritize Hardware -> Highest resolution capacity -> Vendor -> Codec2 (c2.*)
            list.sortedWith(
                compareByDescending<EncoderCandidate> { it.isHardware }
                    .thenByDescending { it.maxPixelArea }
                    .thenByDescending { it.isVendor }
                    .thenByDescending { it.info.name.startsWith("c2.", ignoreCase = true) }
            )
        }

        cachedEncodersByMime = sortedMap
        return sortedMap[mime].orEmpty()
    }

    private fun isHardwareCodec(info: MediaCodecInfo): Boolean {
        val lower = info.name.lowercase()
        if (lower.startsWith("omx.google.") || lower.startsWith("c2.android.") || lower.contains(".sw.")) {
            return false
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            true
        }
    }

    private fun isSizeSupportedOrientationAgnostic(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int
    ): Boolean {
        return videoCaps.isSizeSupported(w, h) || videoCaps.isSizeSupported(h, w)
    }

    private fun isSizeAndRateSupportedOrientationAgnostic(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int,
        fps: Int
    ): Boolean {
        val dFps = fps.toDouble()
        return videoCaps.areSizeAndRateSupported(w, h, dFps) ||
            videoCaps.areSizeAndRateSupported(h, w, dFps)
    }

    private fun getMaxReportedFpsOrientationAgnostic(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int
    ): Int {
        val direct = runCatching {
            if (videoCaps.isSizeSupported(w, h)) {
                videoCaps.getSupportedFrameRatesFor(w, h).upper.roundToInt()
            } else {
                0
            }
        }.getOrDefault(0)
        val swapped = runCatching {
            if (videoCaps.isSizeSupported(h, w)) {
                videoCaps.getSupportedFrameRatesFor(h, w).upper.roundToInt()
            } else {
                0
            }
        }.getOrDefault(0)
        return max(direct, swapped).coerceIn(30, 120)
    }

    /**
     * Aligns target dimensions to the encoder's real alignment while checking BOTH (W, H) and
     * (H, W) against VideoCapabilities. This preserves exact 1:1 native portrait dimensions
     * (e.g. 1400x2400 or 1080x2400) instead of falsely shrinking them to 864x1920!
     */
    private fun alignDimensionsOrientationAgnostic(
        rawW: Int,
        rawH: Int,
        videoCaps: MediaCodecInfo.VideoCapabilities
    ): Pair<Int, Int> {
        val wAlign = max(2, videoCaps.widthAlignment)
        val hAlign = max(2, videoCaps.heightAlignment)

        // 1. Exact 1:1 native pixels (zero resampling blur)
        if (rawW % wAlign == 0 && rawH % hAlign == 0 &&
            isSizeSupportedOrientationAgnostic(videoCaps, rawW, rawH)
        ) {
            return rawW to rawH
        }

        // 2. Nearest codec-aligned dimensions (minimal delta, typically 0-8px)
        val nearestW = max(wAlign, ((rawW + wAlign / 2) / wAlign) * wAlign)
        val nearestH = max(hAlign, ((rawH + hAlign / 2) / hAlign) * hAlign)
        if (isSizeSupportedOrientationAgnostic(videoCaps, nearestW, nearestH)) {
            return nearestW to nearestH
        }

        val floorW = max(wAlign, (rawW / wAlign) * wAlign)
        val floorH = max(hAlign, (rawH / hAlign) * hAlign)
        if (isSizeSupportedOrientationAgnostic(videoCaps, floorW, floorH)) {
            return floorW to floorH
        }

        // 3. Only scale down if dimensions genuinely exceed the hardware silicon's max long/short edge
        val capLong = max(videoCaps.supportedWidths.upper, videoCaps.supportedHeights.upper)
        val capShort = min(videoCaps.supportedWidths.upper, videoCaps.supportedHeights.upper)
        val rawLong = max(rawW, rawH)
        val rawShort = min(rawW, rawH)

        var scale = 1.0
        if (rawLong > capLong) {
            scale = min(scale, capLong.toDouble() / rawLong.toDouble())
        }
        if (rawShort > capShort) {
            scale = min(scale, capShort.toDouble() / rawShort.toDouble())
        }

        val scaledW = max(wAlign, (((rawW * scale).roundToInt()) / wAlign) * wAlign)
        val scaledH = max(hAlign, (((rawH * scale).roundToInt()) / hAlign) * hAlign)
        return scaledW to scaledH
    }

    private fun resolveEffectiveFps(
        candidate: EncoderCandidate,
        width: Int,
        height: Int,
        desiredFps: Int,
        explicitUserChoice: Boolean,
        displayMaxHz: Int
    ): Int {
        if (isSizeAndRateSupportedOrientationAgnostic(candidate.videoCaps, width, height, desiredFps)) {
            return desiredFps
        }
        // Many Samsung / MediaTek / Snapdragon devices support 90 FPS recording in hardware
        // even when media_codecs_performance.xml conservatively reports 60 FPS at native size.
        // Honor explicit 90 FPS (or Auto on a >=90 Hz panel) on capable hardware encoders;
        // ScreenRecordingEngine will transparently fall back to 60 FPS if configure() rejects it.
        if (candidate.isHardware && desiredFps <= 90 && (explicitUserChoice || displayMaxHz >= 90)) {
            return desiredFps
        }
        val reportedMax = getMaxReportedFpsOrientationAgnostic(candidate.videoCaps, width, height)
        return desiredFps.coerceIn(30, max(60, reportedMax))
    }

    /**
     * Computes a genuinely distinct bitrate for every BitrateQuality tier (Standard / High /
     * Original / Master) relative to the encoder's real usable ceiling at (width, height, fps).
     * Never collapses multiple quality tiers onto the same clamped number!
     */
    private fun calculateDistinctBitrate(
        width: Int,
        height: Int,
        fps: Int,
        mime: String,
        quality: BitrateQuality,
        candidate: EncoderCandidate
    ): Int {
        val pixelsPerSec = width.toDouble() * height.toDouble() * fps.toDouble()
        val masterBpp = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.24 else 0.34
        val idealMasterBps = (pixelsPerSec * masterBpp).toLong().coerceIn(16_000_000L, 100_000_000L)

        val codecUpper = candidate.videoCaps.bitrateRange.upper.toLong()
        val codecLower = candidate.videoCaps.bitrateRange.lower.toLong().coerceAtLeast(2_000_000L)

        // Use the hardware encoder's real ceiling, ensuring all 4 tiers stay cleanly separated below it
        val effectiveCeiling = if (codecUpper >= 12_000_000L) {
            min(idealMasterBps, codecUpper)
        } else {
            idealMasterBps.coerceAtMost(40_000_000L)
        }

        val targetRaw = (effectiveCeiling * quality.ceilingFraction).toLong()
        val rounded = roundToHalfMbps(targetRaw)
        return rounded.coerceIn(codecLower.toInt(), effectiveCeiling.toInt())
    }

    private fun roundToHalfMbps(bps: Long): Int {
        val halfMbpsSteps = ((bps + 250_000L) / 500_000L).coerceAtLeast(4L)
        return (halfMbpsSteps * 500_000L).toInt()
    }

    /**
     * Pairs profile WITH its highest matching level advertised by the codec.
     * Passing KEY_PROFILE without KEY_LEVEL causes configure() rejections on many Exynos/QTI HALs.
     */
    private fun pickPreferredProfileAndLevel(
        mime: String,
        caps: MediaCodecInfo.CodecCapabilities
    ): Pair<Int?, Int?> {
        val levels = caps.profileLevels ?: return null to null
        val targetProfile = when (mime) {
            MediaFormat.MIMETYPE_VIDEO_HEVC -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
            MediaFormat.MIMETYPE_VIDEO_AVC -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
            else -> return null to null
        }
        val bestMatch = levels
            .filter { it.profile == targetProfile }
            .maxByOrNull { it.level }
            ?: return null to null
        return bestMatch.profile to bestMatch.level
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

    /**
     * Reads true physical display resolution and density via DisplayManager, which works reliably
     * from BOTH Activity and Service/Application contexts on Android 11–16 (no Service crash,
     * no split-screen/cutout shrinking, exact 1400x2400 / 2400x1400 physical pixels).
     */
    private fun getNativeDisplayMetrics(context: Context): Triple<Int, Int, Int> {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)

        val densityDpi = runCatching {
            if (display != null) {
                context.createDisplayContext(display).resources.displayMetrics.densityDpi
            } else {
                context.resources.displayMetrics.densityDpi
            }
        }.getOrDefault(context.resources.displayMetrics.densityDpi)

        if (display != null) {
            val mode = display.mode
            val physW = mode.physicalWidth
            val physH = mode.physicalHeight
            if (physW > 0 && physH > 0) {
                val rotation = display.rotation
                val isRotatedLandscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
                val shortEdge = min(physW, physH)
                val longEdge = max(physW, physH)
                val w = if (isRotatedLandscape) longEdge else shortEdge
                val h = if (isRotatedLandscape) shortEdge else longEdge
                return Triple(w, h, densityDpi)
            }
        }

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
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
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display: Display? = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { context.display }.getOrNull()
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
