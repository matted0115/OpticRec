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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-aware display & video encoder resolver.
 *
 * Key engineering guarantees:
 * 1. Accurately reads EVERY device's live active full-screen display resolution & refresh rate.
 * 2. Unlocks true 1:1 native resolution (e.g. 1080×2400 = 2.59 MP, 1440×3120 = 4.49 MP) by:
 *    - Testing exactEven (1080), floorAlign (1072), AND ceilAlign (1088) so 16-pixel alignment
 *      codecs (Exynos/MediaTek) never falsely reject 1080 or overflow supportedHeights.upper=1080.
 *    - Passing explicit Level 5.0 / 5.1 during configure() probing when pixel area > 2,097,152 px
 *      (Level 4.1 ceiling!), which unlocks 1080×2400 / 2400×1080 on HALs that default to Level 4.1.
 *    - Prioritizing XML-backed direct (w×h) and 90°-rotated (h×w) matches before bypass probes
 *      so Codec2 HAL session pools are NEVER exhausted.
 * 3. Prefers H.264 HW on ties in AUTO mode for rock-solid locked 60/90/120 FPS without VPU stalls.
 * 4. Caches resolved configs by display geometry + settings for 0ms resume and zero UI jank.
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

    private data class ScoredCodecChoice(
        val candidate: EncoderCandidate,
        val size: ResolvedSurfaceSize,
        val achievableFps: Int,
        val meetsDesiredFps: Boolean,
        val meets60Fps: Boolean
    ) {
        val pixelArea: Long
            get() = size.displayW.toLong() * size.displayH.toLong()
        val isAvc: Boolean
            get() = candidate.mime == MediaFormat.MIMETYPE_VIDEO_AVC
        val isDirectZeroCopy: Boolean
            get() = size.rotationDegrees == 0
    }

    @Volatile
    private var cachedEncodersByMime: Map<String, List<EncoderCandidate>>? = null

    private val probeLock = Any()
    private val configureSupportCache = ConcurrentHashMap<String, Boolean>()
    private val resolvedConfigCache = ConcurrentHashMap<String, ResolvedEncoderConfig>()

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

        val avcCandidates = findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_AVC)
        val hevcCandidates = findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_HEVC)

        val bestAvc = avcCandidates.firstOrNull()
        val bestHevc = hevcCandidates.firstOrNull()

        val bestPrimary = bestAvc?.takeIf { it.isHardware }
            ?: bestHevc?.takeIf { it.isHardware }
            ?: bestAvc
            ?: bestHevc

        val encoderMaxFps = bestPrimary?.let { candidate ->
            getMaxReportedFpsOrientationAgnostic(candidate.videoCaps, nativeW, nativeH)
        } ?: 60

        val maxFps = max(encoderMaxFps, maxHz).coerceIn(30, 120)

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

    fun buildFastInitialConfig(context: Context): ResolvedEncoderConfig {
        val (nativeW, nativeH, densityDpi) = getNativeDisplayMetrics(context)
        val (currentHz, maxHz) = getRefreshRates(context)
        val evenW = max(320, (nativeW / 2) * 2)
        val evenH = max(320, (nativeH / 2) * 2)
        val panelHz = max(currentHz, maxHz)
        val fps = when {
            panelHz >= 115 -> 120
            panelHz >= 85 -> 90
            panelHz >= 55 -> 60
            else -> 30
        }
        return ResolvedEncoderConfig(
            codecName = "",
            mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
            codecDisplayLabel = "H.264 HW",
            isHardwareAccelerated = true,
            width = evenW,
            height = evenH,
            encoderWidth = evenW,
            encoderHeight = evenH,
            rotationDegrees = 0,
            isDownscaledByHardwareLimit = false,
            densityDpi = densityDpi,
            fps = fps,
            bitrateBps = 22_000_000,
            supportsVbr = true,
            preferredProfile = null,
            preferredLevel = null,
            maxSupportedWidth = max(evenW, evenH),
            maxSupportedHeight = max(evenW, evenH),
            widthAlignment = 2,
            heightAlignment = 2
        )
    }

    fun resolveConfig(
        context: Context,
        settings: RecordingSettings
    ): ResolvedEncoderConfig {
        val (nativeW, nativeH, densityDpi) = getNativeDisplayMetrics(context)
        val (currentHz, maxHz) = getRefreshRates(context)

        val cacheKey = buildString {
            append(nativeW).append('x').append(nativeH).append('|')
            append(currentHz).append('/').append(maxHz).append('|')
            append(densityDpi).append('|')
            append(settings.resolution.name).append('|')
            append(settings.orientation.name).append('|')
            append(settings.fpsOption.name).append('|')
            append(settings.codecPreference.name).append('|')
            append(settings.bitrateQuality.name)
        }
        resolvedConfigCache[cacheKey]?.let { return it }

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

        val panelTargetHz = max(currentHz, maxHz)
        val desiredFps = when (settings.fpsOption) {
            FpsOption.AUTO -> when {
                panelTargetHz >= 115 -> 120
                panelTargetHz >= 85 -> 90
                panelTargetHz >= 55 -> 60
                else -> panelTargetHz.coerceIn(30, 60)
            }
            FpsOption.FPS_60 -> 60
            FpsOption.FPS_90 -> 90
            FpsOption.FPS_120 -> 120
        }

        val (chosen, resolvedSize) = selectCandidateAndExactSize(
            codecPreference = settings.codecPreference,
            rawW = targetRawW,
            rawH = targetRawH,
            desiredFps = desiredFps
        )

        val result = if (chosen != null) {
            val effectiveFps = resolveEffectiveFps(
                candidate = chosen,
                width = resolvedSize.encoderW,
                height = resolvedSize.encoderH,
                desiredFps = desiredFps,
                explicitUserChoice = settings.fpsOption != FpsOption.AUTO,
                displayMaxHz = panelTargetHz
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

            ResolvedEncoderConfig(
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
        } else {
            val fallbackW = max(320, (targetRawW / 2) * 2)
            val fallbackH = max(320, (targetRawH / 2) * 2)
            val fallbackMime = if (settings.codecPreference == CodecPreference.HEVC_H265) {
                MediaFormat.MIMETYPE_VIDEO_HEVC
            } else {
                MediaFormat.MIMETYPE_VIDEO_AVC
            }
            val fallbackCeiling = if (fallbackMime == MediaFormat.MIMETYPE_VIDEO_HEVC) 34_000_000 else 44_000_000
            val fallbackBitrate = roundToHalfMbps((fallbackCeiling * settings.bitrateQuality.ceilingFraction).toLong())
            ResolvedEncoderConfig(
                codecName = "",
                mimeType = fallbackMime,
                codecDisplayLabel = if (fallbackMime == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265" else "H.264",
                isHardwareAccelerated = false,
                width = fallbackW,
                height = fallbackH,
                encoderWidth = fallbackW,
                encoderHeight = fallbackH,
                rotationDegrees = 0,
                isDownscaledByHardwareLimit = false,
                densityDpi = densityDpi,
                fps = desiredFps.coerceIn(30, 120),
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

        if (resolvedConfigCache.size > 48) {
            resolvedConfigCache.clear()
        }
        resolvedConfigCache[cacheKey] = result
        return result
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
     * Evaluates hardware H.264 (AVC) and H.265 (HEVC) encoders.
     * In AUTO mode, prioritizes:
     *   1. 1:1 native resolution (never downscale if any HW encoder handles full native!)
     *   2. Highest pixel area
     *   3. Meets desired FPS (60/90/120)
     *   4. Meets 60 FPS
     *   5. Direct zero-copy surface (rotationDegrees == 0)
     *   6. H.264 HW tie-breaker (2x-3x faster per frame on mobile VPUs -> rock-solid 60/90 FPS!)
     */
    private fun selectCandidateAndExactSize(
        codecPreference: CodecPreference,
        rawW: Int,
        rawH: Int,
        desiredFps: Int
    ): Pair<EncoderCandidate?, ResolvedSurfaceSize> {
        if (codecPreference == CodecPreference.AUTO) {
            // Evaluate up to 2 hardware encoders per MIME so alternative vendor C2/OMX encoders are checked
            val hwCandidates = (
                findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_AVC).filter { it.isHardware }.take(2) +
                    findVideoEncoders(MediaFormat.MIMETYPE_VIDEO_HEVC).filter { it.isHardware }.take(2)
                )

            val scoredChoices = hwCandidates.map { candidate ->
                val resolved = probeNativeSizeOnCodec(candidate, rawW, rawH)
                    ?: probeLargestWorkingSize(candidate, rawW, rawH)
                val achievable = getAchievableFpsCeiling(
                    candidate.videoCaps,
                    resolved.encoderW,
                    resolved.encoderH
                )
                val meetsDesired = isAchievableFpsSupported(
                    candidate.videoCaps,
                    resolved.encoderW,
                    resolved.encoderH,
                    desiredFps
                )
                val meets60 = isAchievableFpsSupported(
                    candidate.videoCaps,
                    resolved.encoderW,
                    resolved.encoderH,
                    desiredFps.coerceAtMost(60)
                )
                ScoredCodecChoice(
                    candidate = candidate,
                    size = resolved,
                    achievableFps = achievable,
                    meetsDesiredFps = meetsDesired,
                    meets60Fps = meets60
                )
            }

            val bestAuto = scoredChoices.sortedWith(
                compareByDescending<ScoredCodecChoice> { !it.size.isDownscaled }
                    .thenByDescending { it.pixelArea }
                    .thenByDescending { it.meetsDesiredFps }
                    .thenByDescending { it.meets60Fps }
                    .thenByDescending { it.isDirectZeroCopy }
                    .thenByDescending { it.isAvc }
                    .thenByDescending { it.achievableFps }
            ).firstOrNull()

            if (bestAuto != null) {
                Log.i(
                    TAG,
                    "AUTO selected ${bestAuto.candidate.info.name} (${bestAuto.candidate.mime}) " +
                        "display=${bestAuto.size.displayW}x${bestAuto.size.displayH} " +
                        "enc=${bestAuto.size.encoderW}x${bestAuto.size.encoderH} " +
                        "rot=${bestAuto.size.rotationDegrees}° achievableFps=${bestAuto.achievableFps}"
                )
                return bestAuto.candidate to bestAuto.size
            }
        }

        val orderedMimes = when (codecPreference) {
            CodecPreference.HEVC_H265 -> listOf(
                MediaFormat.MIMETYPE_VIDEO_HEVC,
                MediaFormat.MIMETYPE_VIDEO_AVC
            )
            CodecPreference.AVC_H264,
            CodecPreference.AUTO -> listOf(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                MediaFormat.MIMETYPE_VIDEO_HEVC
            )
        }

        val hwByMime = orderedMimes.map { mime ->
            mime to findVideoEncoders(mime).filter { it.isHardware }.take(2)
        }

        for ((_, hwEncoders) in hwByMime) {
            for (candidate in hwEncoders) {
                val nativeSize = probeNativeSizeOnCodec(candidate, rawW, rawH)
                if (nativeSize != null) {
                    return candidate to nativeSize
                }
            }
        }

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

        for (mime in orderedMimes) {
            val swEncoders = findVideoEncoders(mime).take(1)
            for (candidate in swEncoders) {
                val nativeSize = probeNativeSizeOnCodec(candidate, rawW, rawH)
                if (nativeSize != null) {
                    return candidate to nativeSize
                }
                return candidate to probeLargestWorkingSize(candidate, rawW, rawH)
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
     * Native resolution probe handling 16-pixel macroblock alignment AND Level 5.0/5.1 cleanly:
     * Builds exactEven (e.g. 1080×2400), floorAlign (e.g. 1072×2400 — fits inside maxHeight=1080!),
     * and ceilAlign (e.g. 1088×2400), then tests:
     *  - Stage 1: XML-supported direct (w × h)
     *  - Stage 2: XML-supported 90° rotated (h × w) — immediate 1-probe win on 4K/2K landscape VPUs
     *  - Stage 3: Beyond-XML configure() bypass (tests exactEven + floorAlign direct & rotated)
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

        val candidates = linkedSetOf<Pair<Int, Int>>()
        candidates += exactEvenW to exactEvenH

        val floorW = max(wAlign, (rawW / wAlign) * wAlign)
        val floorH = max(hAlign, (rawH / hAlign) * hAlign)
        if (abs(floorW - exactEvenW) <= 16 && abs(floorH - exactEvenH) <= 16) {
            candidates += floorW to floorH
        }

        val ceilW = max(wAlign, ((rawW + wAlign - 1) / wAlign) * wAlign)
        val ceilH = max(hAlign, ((rawH + hAlign - 1) / hAlign) * hAlign)
        if (abs(ceilW - exactEvenW) <= 16 && abs(ceilH - exactEvenH) <= 16) {
            candidates += ceilW to ceilH
        }

        // Stage 1: Direct orientation backed by VideoCapabilities
        for ((w, h) in candidates) {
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

        // Stage 2: Portrait -> Landscape 90° rotation backed by VideoCapabilities
        if (rawH > rawW) {
            for ((w, h) in candidates) {
                if (candidate.videoCaps.isSizeSupported(h, w) &&
                    canCodecConfigureSize(candidate, h, w)
                ) {
                    Log.i(
                        TAG,
                        "XML-backed 90° native match: ${candidate.info.name} encodes " +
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

        // Stage 3: Bypass conservative media_codecs.xml caps using exactEven & floorAlign
        val bypassTargets = listOf(exactEvenW to exactEvenH, floorW to floorH).distinct()
        for ((w, h) in bypassTargets) {
            if (canCodecConfigureSize(candidate, w, h)) {
                Log.i(TAG, "Direct native probe succeeded beyond XML cap: ${candidate.info.name} ${w}x${h}")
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
        if (rawH > rawW) {
            for ((w, h) in bypassTargets) {
                if (canCodecConfigureSize(candidate, h, w)) {
                    Log.i(TAG, "90° native probe succeeded beyond XML cap: ${candidate.info.name} ${h}x${w}")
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
     * Only reached if the hardware silicon genuinely throws at native resolution in BOTH
     * direct and 90°-rotated orientations. Probes high-resolution descending steps (including
     * Level 4.1 optimal fit 2144 / 2048 before 1920) with tight bounds so HAL is never spammed.
     */
    private fun probeLargestWorkingSize(
        candidate: EncoderCandidate,
        rawW: Int,
        rawH: Int
    ): ResolvedSurfaceSize {
        val wAlign = max(2, candidate.videoCaps.widthAlignment)
        val hAlign = max(2, candidate.videoCaps.heightAlignment)
        val rawLong = max(rawW, rawH)
        val rawShort = min(rawW, rawH)
        val capW = candidate.videoCaps.supportedWidths.upper
        val capH = candidate.videoCaps.supportedHeights.upper
        val capLong = max(capW, capH)
        val capShort = min(capW, capH)

        var fitScale = 1.0
        if (rawLong > capLong) fitScale = min(fitScale, capLong.toDouble() / rawLong.toDouble())
        if (rawShort > capShort) fitScale = min(fitScale, capShort.toDouble() / rawShort.toDouble())
        val computedMaxLong = (rawLong * fitScale).roundToInt().coerceAtMost(rawLong - 16)

        val probeLongEdges = listOf(2304, 2144, 2048, computedMaxLong, 1920, 1280)
            .filter { it in 640 until rawLong }
            .distinct()
            .sortedDescending()

        for (targetLong in probeLongEdges) {
            val scale = targetLong.toDouble() / rawLong.toDouble()
            val w = max(wAlign, (((rawW * scale).roundToInt()) / wAlign) * wAlign)
            val h = max(hAlign, (((rawH * scale).roundToInt()) / hAlign) * hAlign)

            if (candidate.videoCaps.isSizeSupported(w, h) && canCodecConfigureSize(candidate, w, h)) {
                return ResolvedSurfaceSize(
                    displayW = w,
                    displayH = h,
                    encoderW = w,
                    encoderH = h,
                    rotationDegrees = 0,
                    isDownscaled = true
                )
            }
            if (h > w && candidate.videoCaps.isSizeSupported(h, w) && canCodecConfigureSize(candidate, h, w)) {
                return ResolvedSurfaceSize(
                    displayW = w,
                    displayH = h,
                    encoderW = h,
                    encoderH = w,
                    rotationDegrees = 90,
                    isDownscaled = true
                )
            }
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

        val fallbackW = max(wAlign, (((rawW * fitScale).roundToInt()) / wAlign) * wAlign)
        val fallbackH = max(hAlign, (((rawH * fitScale).roundToInt()) / hAlign) * hAlign)
        val useRotatedFallback = fallbackH > fallbackW &&
            !candidate.videoCaps.isSizeSupported(fallbackW, fallbackH) &&
            candidate.videoCaps.isSizeSupported(fallbackH, fallbackW)

        return ResolvedSurfaceSize(
            displayW = fallbackW,
            displayH = fallbackH,
            encoderW = if (useRotatedFallback) fallbackH else fallbackW,
            encoderH = if (useRotatedFallback) fallbackW else fallbackH,
            rotationDegrees = if (useRotatedFallback) 90 else 0,
            isDownscaled = fallbackW < rawW || fallbackH < rawH
        )
    }

    /**
     * Thread-safe MediaCodec.configure() capability check.
     * For > 2.09 MP frames (such as 1080×2400 = 2.59 MP), explicitly tries Level 5.0 / 5.1 first
     * so codecs that default to Level 4.1 (2.09 MP ceiling) do not falsely reject native 20:9 displays!
     * Never permanently caches `false` on transient/resource-busy CodecExceptions.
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

        synchronized(probeLock) {
            configureSupportCache[key]?.let { return it }

            val minBps = candidate.videoCaps.bitrateRange.lower.coerceAtLeast(1_000_000)
            val maxBps = candidate.videoCaps.bitrateRange.upper.coerceAtLeast(minBps)
            val probeBitrate = 8_000_000.coerceIn(minBps, maxBps)
            val needsLevel5 = w.toLong() * h.toLong() > 2_097_152L

            var transientFailure = false

            fun attempt(withLevel: Boolean): Boolean {
                return try {
                    val format = MediaFormat.createVideoFormat(mime, w, h).apply {
                        setInteger(
                            MediaFormat.KEY_COLOR_FORMAT,
                            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, probeBitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                        if (withLevel) {
                            val (profile, level) = pickPreferredProfileAndLevel(
                                mime,
                                candidate.capabilities,
                                w,
                                h
                            )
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
                } catch (e: MediaCodec.CodecException) {
                    if (e.isTransient || e.isRecoverable ||
                        e.errorCode == MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE
                    ) {
                        transientFailure = true
                        Log.w(TAG, "Transient CodecException probing $codecName ${w}x${h}: ${e.diagnosticInfo}")
                    }
                    false
                } catch (_: Exception) {
                    false
                }
            }

            val supported = if (needsLevel5) {
                attempt(withLevel = true) || (!transientFailure && attempt(withLevel = false))
            } else {
                attempt(withLevel = false)
            }

            if (supported || !transientFailure) {
                configureSupportCache[key] = supported
            }
            return supported
        }
    }

    private fun findVideoEncoders(mime: String): List<EncoderCandidate> {
        val existing = cachedEncodersByMime
        if (existing != null) {
            return existing[mime].orEmpty()
        }

        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val grouped = mutableMapOf<String, MutableList<EncoderCandidate>>()
        val targetMimes = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)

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
                    .thenByDescending { it.info.name.startsWith("c2.", ignoreCase = true) }
                    .thenByDescending { it.isVendor }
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

    /**
     * Estimates real hardware VPU frame-rate throughput at (w, h) even when media_codecs.xml
     * omits tall aspect ratios like 1080×2400 (which passed live MediaCodec.configure() probing).
     */
    private fun estimateHardwareThroughputFps(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int
    ): Int {
        val targetPixels = w.toDouble() * h.toDouble()
        if (targetPixels <= 0.0) return 60

        val refSizes = listOf(1920 to 1080, 1280 to 720, 3840 to 2160)
        var bestEstimated = 0
        for ((rw, rh) in refSizes) {
            if (!videoCaps.isSizeSupported(rw, rh)) continue
            val refRate = runCatching {
                videoCaps.getAchievableFrameRatesFor(rw, rh)?.upper
                    ?: videoCaps.getSupportedFrameRatesFor(rw, rh).upper
            }.getOrNull() ?: continue
            if (refRate <= 0.0) continue
            val scaled = ((refRate * rw.toDouble() * rh.toDouble()) / targetPixels).roundToInt()
            if (scaled > bestEstimated) bestEstimated = scaled
        }
        return bestEstimated.coerceIn(30, 120)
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
        val reported = max(direct, swapped)
        if (reported > 0) return reported.coerceIn(30, 120)
        return estimateHardwareThroughputFps(videoCaps, w, h)
    }

    private fun getAchievableFpsCeiling(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int
    ): Int {
        val directAchievable = runCatching {
            if (videoCaps.isSizeSupported(w, h)) {
                videoCaps.getAchievableFrameRatesFor(w, h)?.upper?.roundToInt()
            } else null
        }.getOrNull()
        val swappedAchievable = runCatching {
            if (videoCaps.isSizeSupported(h, w)) {
                videoCaps.getAchievableFrameRatesFor(h, w)?.upper?.roundToInt()
            } else null
        }.getOrNull()
        val bestAchievable = listOfNotNull(directAchievable, swappedAchievable).maxOrNull()
        if (bestAchievable != null && bestAchievable > 0) {
            return bestAchievable.coerceIn(30, 120)
        }
        return getMaxReportedFpsOrientationAgnostic(videoCaps, w, h)
    }

    private fun isAchievableFpsSupported(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int,
        fps: Int
    ): Boolean {
        val xmlKnowsSize = videoCaps.isSizeSupported(w, h) || videoCaps.isSizeSupported(h, w)
        if (!xmlKnowsSize) {
            // Size passed live configure() probe beyond stale XML table: check real VPU throughput
            return estimateHardwareThroughputFps(videoCaps, w, h) >= (fps * 0.88).roundToInt()
        }
        if (!isSizeAndRateSupportedOrientationAgnostic(videoCaps, w, h, fps)) {
            return false
        }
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
            return bestAchievable >= (fps * 0.90)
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
        val panelCap = displayMaxHz.coerceIn(60, 120)
        if (!explicitUserChoice) {
            // In AUTO mode, match the panel's native refresh rate (60/90/120 Hz) whenever hardware supports it
            val steps = listOf(120, 90, 60, 30).filter { it <= desiredFps }
            for (step in steps) {
                if (isAchievableFpsSupported(candidate.videoCaps, width, height, step)) {
                    return step
                }
            }
            return desiredFps.coerceIn(30, panelCap)
        }

        // Explicit user FPS selection (60 / 90 / 120): always honor up to panel refresh rate on HW codecs;
        // runtime ScreenRecordingEngine Tier 5 still safely steps down only if HAL rejects at configure().
        if (candidate.isHardware && desiredFps <= panelCap) {
            return desiredFps
        }
        val reportedMax = getMaxReportedFpsOrientationAgnostic(candidate.videoCaps, width, height)
        return desiredFps.coerceIn(30, max(60, min(reportedMax, panelCap)))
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
        // Crisp visually-lossless bitrate curves calibrated so mobile VPUs never stall at 60/90/120 FPS
        val masterBpp = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.13 else 0.18
        val maxCeiling = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 38_000_000L else 48_000_000L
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
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel52,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41
                    )
                } else {
                    listOf(
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4
                    )
                }
            }
            MediaFormat.MIMETYPE_VIDEO_AVC -> {
                if (pixels > 2_097_152L) {
                    listOf(
                        MediaCodecInfo.CodecProfileLevel.AVCLevel52,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel51,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel5,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel42
                    )
                } else {
                    listOf(
                        MediaCodecInfo.CodecProfileLevel.AVCLevel51,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel5,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel42,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel41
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
            ResolutionOption.SD_540 -> 540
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val maxBounds = runCatching {
                val wm = context.getSystemService(WindowManager::class.java)
                wm?.maximumWindowMetrics?.bounds
            }.getOrNull()
            if (maxBounds != null && maxBounds.width() > 0 && maxBounds.height() > 0) {
                return Triple(maxBounds.width(), maxBounds.height(), densityDpi)
            }
        }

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
        @Suppress("DEPRECATION")
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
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

        val currentHz = display?.mode?.refreshRate?.roundToInt()?.coerceAtLeast(30) ?: 60
        val maxHz = display?.supportedModes
            ?.maxOfOrNull { it.refreshRate.roundToInt() }
            ?.coerceAtLeast(currentHz)
            ?: currentHz

        return currentHz to maxHz
    }
}
