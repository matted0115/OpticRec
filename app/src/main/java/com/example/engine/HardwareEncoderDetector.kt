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
            val (alignedW, alignedH) = resolvedSize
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
                maxSupportedWidth = max(chosen.videoCaps.supportedWidths.upper, alignedW),
                maxSupportedHeight = max(chosen.videoCaps.supportedHeights.upper, alignedH),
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
     * Selects the best hardware encoder AND verifies exact native resolution via real
     * MediaCodec.configure() probing — never trusting a conservative 1920x1080 XML cap
     * when the actual hardware encoder accepts full 1080x2400 / 1400x2400!
     */
    private fun selectCandidateAndExactSize(
        orderedMimes: List<String>,
        rawW: Int,
        rawH: Int,
        desiredFps: Int
    ): Pair<EncoderCandidate?, Pair<Int, Int>> {
        val hwByMime = orderedMimes.map { mime ->
            mime to findVideoEncoders(mime).filter { it.isHardware }
        }

        // Pass 1: Preferred MIME first — find a hardware encoder that genuinely accepts exact/aligned native size
        for ((_, hwEncoders) in hwByMime) {
            for (candidate in hwEncoders) {
                val nativeSize = probeNativeSizeOnCodec(candidate, rawW, rawH)
                if (nativeSize != null) {
                    return candidate to nativeSize
                }
            }
        }

        // Pass 2: If every hardware encoder genuinely rejected rawW x rawH in MediaCodec.configure(),
        // find the largest working aspect-preserving resolution on the preferred hardware encoder
        val primaryHw = hwByMime.firstOrNull { it.second.isNotEmpty() }?.second?.firstOrNull()
        if (primaryHw != null) {
            val largestWorking = probeLargestWorkingSize(primaryHw, rawW, rawH)
            return primaryHw to largestWorking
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
        return null to (evenW to evenH)
    }

    /**
     * Tests whether [candidate] actually accepts full native (rawW x rawH) without downscaling:
     * 1. Exact even pixels (e.g. 1080x2400 or 1400x2400) — first via VideoCapabilities, then real configure() probe!
     * 2. Minimal codec-alignment pixels (e.g. 16px-aligned if silicon requires macroblock alignment).
     * Returns null ONLY if real MediaCodec.configure() genuinely throws for full native size.
     */
    private fun probeNativeSizeOnCodec(
        candidate: EncoderCandidate,
        rawW: Int,
        rawH: Int
    ): Pair<Int, Int>? {
        val exactEvenW = max(2, (rawW / 2) * 2)
        val exactEvenH = max(2, (rawH / 2) * 2)

        val wAlign = max(2, candidate.videoCaps.widthAlignment)
        val hAlign = max(2, candidate.videoCaps.heightAlignment)

        // Candidate sizes to test in order (exact 1:1 first, then minimal alignment)
        val attempts = linkedSetOf<Pair<Int, Int>>()
        attempts += exactEvenW to exactEvenH

        val nearW = max(wAlign, ((rawW + wAlign / 2) / wAlign) * wAlign)
        val nearH = max(hAlign, ((rawH + hAlign / 2) / hAlign) * hAlign)
        attempts += nearW to nearH

        val floorW = max(wAlign, (rawW / wAlign) * wAlign)
        val floorH = max(hAlign, (rawH / hAlign) * hAlign)
        attempts += floorW to floorH

        // Also test floor and ceil 16px alignment in case a vendor HAL requires macroblock multiples
        val mb16FloorW = max(16, (rawW / 16) * 16)
        val mb16FloorH = max(16, (rawH / 16) * 16)
        attempts += mb16FloorW to mb16FloorH

        val mb16CeilW = max(16, ((rawW + 15) / 16) * 16)
        val mb16CeilH = max(16, ((rawH + 15) / 16) * 16)
        attempts += mb16CeilW to mb16CeilH

        for ((w, h) in attempts) {
            if (isSizeSupportedOrientationAgnostic(candidate.videoCaps, w, h) &&
                canCodecConfigureSize(candidate, w, h)
            ) {
                return w to h
            }
        }

        // Bypass conservative media_codecs.xml caps (e.g. 1920x1080 XML on 2400x1080 silicon):
        // probe REAL MediaCodec.configure() directly with safe clamped bitrate & 30 FPS!
        for ((w, h) in attempts) {
            if (canCodecConfigureSize(candidate, w, h)) {
                Log.i(
                    TAG,
                    "Real probe succeeded beyond XML cap: ${candidate.info.name} supports ${w}x${h}"
                )
                return w to h
            }
        }

        return null
    }

    /**
     * Only reached if the hardware silicon genuinely throws in MediaCodec.configure() at full native
     * resolution. Probes descending high-resolution steps before falling back to VideoCapabilities cap.
     */
    private fun probeLargestWorkingSize(
        candidate: EncoderCandidate,
        rawW: Int,
        rawH: Int
    ): Pair<Int, Int> {
        val wAlign = max(2, candidate.videoCaps.widthAlignment)
        val hAlign = max(2, candidate.videoCaps.heightAlignment)
        val rawLong = max(rawW, rawH)
        val capLong = max(candidate.videoCaps.supportedWidths.upper, candidate.videoCaps.supportedHeights.upper)
        val capShort = min(candidate.videoCaps.supportedWidths.upper, candidate.videoCaps.supportedHeights.upper)

        // Probe intermediate ceilings (e.g. 2304, 2160, 2048, capLong) so we never drop lower than necessary
        val longEdgeSteps = listOf(2304, 2160, 2048, capLong, 1920, 1600, 1280)
            .filter { it in 640 until rawLong }
            .distinct()
            .sortedDescending()

        for (targetLong in longEdgeSteps) {
            val scale = targetLong.toDouble() / rawLong.toDouble()
            val w = max(wAlign, (((rawW * scale).roundToInt()) / wAlign) * wAlign)
            val h = max(hAlign, (((rawH * scale).roundToInt()) / hAlign) * hAlign)
            if (canCodecConfigureSize(candidate, w, h)) {
                return w to h
            }
        }

        var scale = 1.0
        val rawShort = min(rawW, rawH)
        if (rawLong > capLong) scale = min(scale, capLong.toDouble() / rawLong.toDouble())
        if (rawShort > capShort) scale = min(scale, capShort.toDouble() / rawShort.toDouble())

        val fallbackW = max(wAlign, (((rawW * scale).roundToInt()) / wAlign) * wAlign)
        val fallbackH = max(hAlign, (((rawH * scale).roundToInt()) / hAlign) * hAlign)
        return fallbackW to fallbackH
    }

    /**
     * Probes whether the actual MediaCodec accepts pixel dimensions (w x h).
     * Uses a conservative bitrate strictly inside videoCaps.bitrateRange and 30 FPS so size probing
     * NEVER falsely fails due to a bitrate or macroblock-per-second ceiling!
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

        val supported = runCatching {
            val format = MediaFormat.createVideoFormat(mime, w, h).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, probeBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val codec = MediaCodec.createByCodecName(codecName)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                true
            } finally {
                runCatching { codec.release() }
            }
        }.getOrDefault(false)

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
        if (candidate.isHardware && desiredFps <= 90 && (explicitUserChoice || displayMaxHz >= 90)) {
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
        val masterBpp = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.24 else 0.34
        val idealMasterBps = (pixelsPerSec * masterBpp).toLong().coerceIn(16_000_000L, 100_000_000L)

        val codecUpper = candidate.videoCaps.bitrateRange.upper.toLong()
        val codecLower = candidate.videoCaps.bitrateRange.lower.toLong().coerceAtLeast(2_000_000L)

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
