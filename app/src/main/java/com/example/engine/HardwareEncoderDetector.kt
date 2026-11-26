package com.example.engine

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.util.Log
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Probes true physical display metrics (via DisplayManager, safe from both Activity and Service),
 * panel refresh rates, arm64-v8a CPU architecture, battery optimization state, and hardware
 * H.265 (HEVC) / H.264 (AVC) encoders using REAL MediaCodec.configure() capability verification.
 *
 * Why real configure() probing matters:
 * Many Android 14/15 phones (including Samsung One UI 7 20:9 displays like 1080x2400 or 1400x2400)
 * declare a conservative 16:9 "1920x1080" upper bound in media_codecs.xml even though the hardware
 * encoder silicon natively encodes full 2400px tall/wide frames. Probing actual MediaCodec.configure()
 * (cached per codec+size) prevents false shrinking to 864x1920 / 1920x864!
 */
object HardwareEncoderDetector {

    private const val TAG = "OpticRecDetector"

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

    private data class ResolvedSurfaceSize(
        val displayW: Int,
        val displayH: Int,
        val encoderW: Int,
        val encoderH: Int,
        val rotationDegrees: Int,
        val isDownscaled: Boolean
    )

    @Volatile
    private var cachedEncodersByMime: Map<String, List<EncoderCandidate>>? = null

    private val configureSupportCache = ConcurrentHashMap<String, Boolean>()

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
            getMaxReportedFpsOrientationAgnostic(candidate.videoCaps, nativeW, nativeH)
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

        val (chosen, resolvedSize) = selectCandidateAndExactSize(
            orderedMimes = orderedMimes,
            rawW = targetRawW,
            rawH = targetRawH,
            desiredFps = desiredFps
        )

        if (chosen != null) {
            val effectiveFps = resolveEffectiveFps(
                candidate = chosen,
                width = resolvedSize.encoderW,
                height = resolvedSize.encoderH,
                desiredFps = desiredFps,
                explicitUserChoice = settings.fpsOption != FpsOption.AUTO,
                displayMaxHz = maxHz
            )
            val bitrate = calculateDistinctBitrate(
                width = resolvedSize.encoderW,
                height = resolvedSize.encoderH,
                fps = effectiveFps,
                mime = chosen.mime,
                quality = settings.bitrateQuality,
                candidate = chosen
            )
            val encCaps = chosen.capabilities.encoderCapabilities
            val supportsVbr = encCaps?.isBitrateModeSupported(
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            ) == true

            val (profile, level) = pickPreferredProfileAndLevel(
                mime = chosen.mime,
                caps = chosen.capabilities,
                width = resolvedSize.encoderW,
                height = resolvedSize.encoderH
            )
            val shortCodec = if (chosen.mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265" else "H.264"
            val accelTag = if (chosen.isHardware) "HW" else "SW"

            return ResolvedEncoderConfig(
                codecName = chosen.info.name,
                mimeType = chosen.mime,
                codecDisplayLabel = "$shortCodec $accelTag",
                isHardwareAccelerated = chosen.isHardware,
                width = resolvedSize.displayW,
                height = resolvedSize.displayH,
                encoderWidth = resolvedSize.encoderW,
                encoderHeight = resolvedSize.encoderH,
                rotationDegrees = resolvedSize.rotationDegrees,
                isDownscaledByHardwareLimit = resolvedSize.isDownscaled,
                densityDpi = densityDpi,
                fps = effectiveFps,
                bitrateBps = bitrate,
                supportsVbr = supportsVbr,
                preferredProfile = profile,
                preferredLevel = level,
                maxSupportedWidth = max(chosen.videoCaps.supportedWidths.upper, resolvedSize.encoderW),
                maxSupportedHeight = max(chosen.videoCaps.supportedHeights.upper, resolvedSize.encoderH),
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
            encoderWidth = fallbackW,
            encoderHeight = fallbackH,
            rotationDegrees = 0,
            isDownscaledByHardwareLimit = false,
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
     * Selects the best hardware encoder AND verifies exact native resolution via real
     * MediaCodec.configure() probing — including explicit Level 5.0/5.1 probing AND
     * zero-copy 90° GPU rotation onto landscape-oriented hardware VPUs (e.g. 2400x1080
     * with MP4 orientationHint=90 when a 4K/2K VPU rejects portrait 1080x2400).
     */
    private fun selectCandidateAndExactSize(
        orderedMimes: List<String>,
        rawW: Int,
        rawH: Int,
        desiredFps: Int
    ): Pair<EncoderCandidate?, ResolvedSurfaceSize> {
        val hwByMime = orderedMimes.map { mime ->
            mime to findVideoEncoders(mime).filter { it.isHardware }
        }

        // Pass 1: Preferred MIME first — find a hardware encoder that accepts 1:1 native size
        // (either directly or via zero-copy 90° GPU rotation onto landscape VPU)
        for ((_, hwEncoders) in hwByMime) {
            for (candidate in hwEncoders) {
                val nativeSize = probeNativeSizeOnCodec(candidate, rawW, rawH)
                if (nativeSize != null) {
                    return candidate to nativeSize
                }
            }
        }

        // Pass 2: If every hardware encoder genuinely rejected full native rawW x rawH in both
        // direct and rotated orientations, pick the hardware encoder that achieves the LARGEST
        // pixel area across ordered MIMEs (e.g., if AVC supports 2K while HEVC caps at 1080p!)
        var bestFallbackCandidate: EncoderCandidate? = null
        var bestFallbackSize: ResolvedSurfaceSize? = null
        for ((_, hwEncoders) in hwByMime) {
            val topHw = hwEncoders.firstOrNull() ?: continue
            val working = probeLargestWorkingSize(topHw, rawW, rawH)
            val area = working.displayW.toLong() * working.displayH.toLong()
            val bestArea = bestFallbackSize?.let { it.displayW.toLong() * it.displayH.toLong() } ?: -1L
            if (area > bestArea) {
                bestFallbackCandidate = topHw
                bestFallbackSize = working
            }
        }
        if (bestFallbackCandidate != null && bestFallbackSize != null) {
            return bestFallbackCandidate to bestFallbackSize
        }

        // Pass 3: Software fallback ONLY if the device literally has zero hardware encoders
        for (mime in orderedMimes) {
            val swEncoders = findVideoEncoders(mime)
            for (candidate in swEncoders) {
                val nativeSize = probeNativeSizeOnCodec(candidate, rawW, rawH)
                if (nativeSize != null) {
                    return candidate to nativeSize
                }
            }
            val firstSw = swEncoders.firstOrNull()
            if (firstSw != null) {
                return firstSw to probeLargestWorkingSize(firstSw, rawW, rawH)
            }
        }

        val evenW = max(320, (rawW / 2) * 2)
        val evenH = max(320, (rawH / 2) * 2)
        return null to ResolvedSurfaceSize(
            displayW = evenW,
            displayH = evenH,
            encoderW = evenW,
            encoderH = evenH,
            rotationDegrees = 0,
            isDownscaled = false
        )
    }

    /**
     * Tests whether [candidate] accepts full native (rawW x rawH) without downscaling:
     * 1. Direct orientation (exact even -> alignment -> 16px macroblock multiples).
     * 2. Swapped landscape orientation (rawH x rawW) + 90° GPU rotation + MP4 orientationHint=90
     *    for portrait screens on hardware VPUs with landscape-biased limits (e.g. 3840x2160 or 2560x1440).
     */
    private fun probeNativeSizeOnCodec(
        candidate: EncoderCandidate,
        rawW: Int,
        rawH: Int
    ): ResolvedSurfaceSize? {
        val exactEvenW = max(2, (rawW / 2) * 2)
        val exactEvenH = max(2, (rawH / 2) * 2)

        val wAlign = max(2, candidate.videoCaps.widthAlignment)
        val hAlign = max(2, candidate.videoCaps.heightAlignment)

        val attempts = linkedSetOf<Pair<Int, Int>>()
        attempts += exactEvenW to exactEvenH

        val nearW = max(wAlign, ((rawW + wAlign / 2) / wAlign) * wAlign)
        val nearH = max(hAlign, ((rawH + hAlign / 2) / hAlign) * hAlign)
        attempts += nearW to nearH

        val floorW = max(wAlign, (rawW / wAlign) * wAlign)
        val floorH = max(hAlign, (rawH / hAlign) * hAlign)
        attempts += floorW to floorH

        val mb16FloorW = max(16, (rawW / 16) * 16)
        val mb16FloorH = max(16, (rawH / 16) * 16)
        attempts += mb16FloorW to mb16FloorH

        val mb16CeilW = max(16, ((rawW + 15) / 16) * 16)
        val mb16CeilH = max(16, ((rawH + 15) / 16) * 16)
        attempts += mb16CeilW to mb16CeilH

        // Stage 1A: Direct orientation backed by VideoCapabilities + real configure()
        for ((w, h) in attempts) {
            if (candidate.videoCaps.isSizeSupported(w, h) &&
                canCodecConfigureSize(candidate, w, h)
            ) {
                return ResolvedSurfaceSize(
                    displayW = w,
                    displayH = h,
                    encoderW = w,
                    encoderH = h,
                    rotationDegrees = 0,
                    isDownscaled = false
                )
            }
        }

        // Stage 1B: Direct orientation bypassing conservative media_codecs.xml caps
        for ((w, h) in attempts) {
            if (canCodecConfigureSize(candidate, w, h)) {
                Log.i(
                    TAG,
                    "Direct probe succeeded beyond XML cap: ${candidate.info.name} supports ${w}x${h}"
                )
                return ResolvedSurfaceSize(
                    displayW = w,
                    displayH = h,
                    encoderW = w,
                    encoderH = h,
                    rotationDegrees = 0,
                    isDownscaled = false
                )
            }
        }

        // Stage 2: Portrait -> Landscape 90° GPU rotation onto landscape-capable VPU
        // (e.g. 1080x2400 portrait screen -> 2400x1080 VPU + orientationHint=90)
        if (rawH > rawW) {
            for ((w, h) in attempts) {
                if (canCodecConfigureSize(candidate, h, w)) {
                    Log.i(
                        TAG,
                        "GPU-rotated native probe succeeded: ${candidate.info.name} encodes " +
                            "${w}x${h} via ${h}x${w} + 90° orientationHint"
                    )
                    return ResolvedSurfaceSize(
                        displayW = w,
                        displayH = h,
                        encoderW = h,
                        encoderH = w,
                        rotationDegrees = 90,
                        isDownscaled = false
                    )
                }
            }
        }

        return null
    }

    /**
     * Only reached if the hardware silicon genuinely throws in MediaCodec.configure() at full native
     * resolution in BOTH direct and rotated orientations. Probes fine descending high-resolution
     * steps (both direct and GPU-rotated) so we never drop lower than the silicon's true ceiling.
     */
    private fun probeLargestWorkingSize(
        candidate: EncoderCandidate,
        rawW: Int,
        rawH: Int
    ): ResolvedSurfaceSize {
        val wAlign = max(2, candidate.videoCaps.widthAlignment)
        val hAlign = max(2, candidate.videoCaps.heightAlignment)
        val rawLong = max(rawW, rawH)
        val capLong = max(candidate.videoCaps.supportedWidths.upper, candidate.videoCaps.supportedHeights.upper)
        val capShort = min(candidate.videoCaps.supportedWidths.upper, candidate.videoCaps.supportedHeights.upper)

        val longEdgeSteps = listOf(2368, 2304, 2240, 2160, 2048, 2000, capLong, 1920, 1600, 1280)
            .filter { it in 640 until rawLong }
            .distinct()
            .sortedDescending()

        for (targetLong in longEdgeSteps) {
            val scale = targetLong.toDouble() / rawLong.toDouble()
            val w = max(wAlign, (((rawW * scale).roundToInt()) / wAlign) * wAlign)
            val h = max(hAlign, (((rawH * scale).roundToInt()) / hAlign) * hAlign)
            if (canCodecConfigureSize(candidate, w, h)) {
                return ResolvedSurfaceSize(
                    displayW = w,
                    displayH = h,
                    encoderW = w,
                    encoderH = h,
                    rotationDegrees = 0,
                    isDownscaled = true
                )
            }
            if (h > w && canCodecConfigureSize(candidate, h, w)) {
                return ResolvedSurfaceSize(
                    displayW = w,
                    displayH = h,
                    encoderW = h,
                    encoderH = w,
                    rotationDegrees = 90,
                    isDownscaled = true
                )
            }
        }

        var scale = 1.0
        val rawShort = min(rawW, rawH)
        if (rawLong > capLong) scale = min(scale, capLong.toDouble() / rawLong.toDouble())
        if (rawShort > capShort) scale = min(scale, capShort.toDouble() / rawShort.toDouble())

        val fallbackW = max(wAlign, (((rawW * scale).roundToInt()) / wAlign) * wAlign)
        val fallbackH = max(hAlign, (((rawH * scale).roundToInt()) / hAlign) * hAlign)
        return ResolvedSurfaceSize(
            displayW = fallbackW,
            displayH = fallbackH,
            encoderW = fallbackW,
            encoderH = fallbackH,
            rotationDegrees = 0,
            isDownscaled = fallbackW < rawW || fallbackH < rawH
        )
    }

    /**
     * Probes whether the actual MediaCodec accepts pixel dimensions (w x h).
     * Tests both minimal format AND explicit Main/High profile + Level 5.0/5.1 in case the
     * vendor Codec2 HAL defaults to Level 4.0 and rejects 1080x2400 (> 2.22M pixels) unless
     * a higher level is declared.
     */
    private fun canCodecConfigureSize(
        candidate: EncoderCandidate,
        w: Int,
        h: Int
    ): Boolean {
        val codecName = candidate.info.name
        val mime = candidate.mime
        if (codecName.isBlank() || w <= 0 || h <= 0) return false
        val key = "$codecName|$mime|${w}x${h}"
        configureSupportCache[key]?.let { return it }

        val minBps = candidate.videoCaps.bitrateRange.lower.coerceAtLeast(1_000_000)
        val maxBps = candidate.videoCaps.bitrateRange.upper.coerceAtLeast(minBps)
        val probeBitrate = 8_000_000.coerceIn(minBps, maxBps)

        fun tryProbe(withProfileLevel: Boolean): Boolean {
            return runCatching {
                val format = MediaFormat.createVideoFormat(mime, w, h).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, probeBitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                    if (withProfileLevel) {
                        val (profile, level) = pickPreferredProfileAndLevel(mime, candidate.capabilities, w, h)
                        if (profile != null && level != null) {
                            setInteger(MediaFormat.KEY_PROFILE, profile)
                            setInteger(MediaFormat.KEY_LEVEL, level)
                        }
                    }
                }
                val codec = MediaCodec.createByCodecName(codecName)
                try {
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    true
                } finally {
                    runCatching { codec.release() }
                }
            }.getOrDefault(false)
        }

        val supported = tryProbe(withProfileLevel = false) || tryProbe(withProfileLevel = true)
        configureSupportCache[key] = supported
        return supported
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

    private fun isAchievableFpsSupported(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int,
        fps: Int
    ): Boolean {
        if (!isSizeAndRateSupportedOrientationAgnostic(videoCaps, w, h, fps)) {
            return false
        }
        // Check OEM-benchmarked achievable frame rates if published (prevents picking 90 FPS on 60 FPS VPUs)
        val directAchievable = runCatching {
            if (videoCaps.isSizeSupported(w, h)) {
                videoCaps.getAchievableFrameRatesFor(w, h)?.upper
            } else null
        }.getOrNull()
        val swappedAchievable = runCatching {
            if (videoCaps.isSizeSupported(h, w)) {
                videoCaps.getAchievableFrameRatesFor(h, w)?.upper
            } else null
        }.getOrNull()
        val bestAchievable = listOfNotNull(directAchievable, swappedAchievable).maxOrNull()
        if (bestAchievable != null) {
            return bestAchievable >= (fps * 0.92)
        }
        return true
    }

    private fun resolveEffectiveFps(
        candidate: EncoderCandidate,
        width: Int,
        height: Int,
        desiredFps: Int,
        explicitUserChoice: Boolean,
        displayMaxHz: Int
    ): Int {
        // In AUTO mode, NEVER force 90 FPS unless the hardware VPU actually reports sustaining 90 FPS;
        // forcing 90 FPS onto a 60 FPS VPU stalls the encoder queue and drops every 2nd frame to 45 FPS!
        if (!explicitUserChoice && desiredFps > 60) {
            return if (isAchievableFpsSupported(candidate.videoCaps, width, height, desiredFps)) {
                desiredFps
            } else {
                60
            }
        }
        if (isAchievableFpsSupported(candidate.videoCaps, width, height, desiredFps)) {
            return desiredFps
        }
        if (explicitUserChoice && candidate.isHardware && desiredFps <= 90 &&
            isSizeAndRateSupportedOrientationAgnostic(candidate.videoCaps, width, height, desiredFps)
        ) {
            return desiredFps
        }
        val reportedMax = getMaxReportedFpsOrientationAgnostic(candidate.videoCaps, width, height)
        return desiredFps.coerceIn(30, max(60, reportedMax))
    }

    private fun calculateDistinctBitrate(
        width: Int,
        height: Int,
        fps: Int,
        mime: String,
        quality: BitrateQuality,
        candidate: EncoderCandidate
    ): Int {
        val pixelsPerSec = width.toDouble() * height.toDouble() * fps.toDouble()
        // Tuned for visually lossless screen recording without CABAC entropy overload on mid-range VPUs
        val masterBpp = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.14 else 0.20
        val maxCeiling = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 42_000_000L else 56_000_000L
        val idealMasterBps = (pixelsPerSec * masterBpp).toLong().coerceIn(10_000_000L, maxCeiling)

        val codecUpper = candidate.videoCaps.bitrateRange.upper.toLong()
        val codecLower = candidate.videoCaps.bitrateRange.lower.toLong().coerceAtLeast(2_000_000L)

        val effectiveCeiling = if (codecUpper >= 10_000_000L) {
            min(idealMasterBps, codecUpper)
        } else {
            idealMasterBps.coerceAtMost(32_000_000L)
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
     * Selects a well-supported Main/High profile and Main-tier level (preferring Level 5.0/5.1
     * for >= 2.2M pixel 20:9 displays like 1080x2400) rather than picking High-tier levels that
     * vendor HALs frequently reject during configure().
     */
    private fun pickPreferredProfileAndLevel(
        mime: String,
        caps: MediaCodecInfo.CodecCapabilities,
        width: Int,
        height: Int
    ): Pair<Int?, Int?> {
        val levels = caps.profileLevels ?: return null to null
        val targetProfile = when (mime) {
            MediaFormat.MIMETYPE_VIDEO_HEVC -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
            MediaFormat.MIMETYPE_VIDEO_AVC -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
            else -> return null to null
        }
        val matchingLevels = levels.filter { it.profile == targetProfile }.map { it.level }.toSet()
        if (matchingLevels.isEmpty()) return null to null

        val pixels = width.toLong() * height.toLong()
        val preferredOrder = when (mime) {
            MediaFormat.MIMETYPE_VIDEO_HEVC -> {
                if (pixels > 2_228_224L) {
                    listOf(
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel52,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41
                    )
                } else {
                    listOf(
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4
                    )
                }
            }
            MediaFormat.MIMETYPE_VIDEO_AVC -> {
                if (pixels > 2_097_152L) {
                    listOf(
                        MediaCodecInfo.CodecProfileLevel.AVCLevel51,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel5,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel52,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel42
                    )
                } else {
                    listOf(
                        MediaCodecInfo.CodecProfileLevel.AVCLevel42,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel5,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel41,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel4
                    )
                }
            }
            else -> emptyList()
        }

        val chosenLevel = preferredOrder.firstOrNull { it in matchingLevels }
            ?: matchingLevels.maxOrNull()
            ?: return null to null
        return targetProfile to chosenLevel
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
                val isRotated = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
                val w = if (isRotated) physH else physW
                val h = if (isRotated) physW else physH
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
