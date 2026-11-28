package com.civiprocam.xiaomi14civi.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.DynamicRangeProfiles
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import com.civiprocam.xiaomi14civi.model.CameraLensInfo

/**
 * Discovers all logical & physical camera sensors on Xiaomi 14 Civi (SM8635 / HyperOS):
 * - Rear Main: 50MP Light Fusion 800 (25mm eq, OIS+EIS, 4K60, RAW)
 * - Rear Tele: 50MP 2x Portrait (50mm eq, EIS, 4K60)
 * - Rear UW:   12MP 120-deg Ultrawide (15mm eq, EIS)
 * - Front Main & UW: Dual 32MP (26mm AF & 18mm UW)
 *
 * Note: On Xiaomi HyperOS, auxiliary physical camera IDs may require either logical multi-camera
 * zoom ratios or system/package allowlisting depending on ROM version. This controller probes both
 * `cameraIdList` and `physicalCameraIds` to expose every sensor accessible to the app.
 */
class MultiLensController(context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    fun discoverAllSensors(): List<CameraLensInfo> {
        val discoveredIds = linkedSetOf<String>()
        cameraManager.cameraIdList.forEach { id ->
            discoveredIds.add(id)
            runCatching {
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.physicalCameraIds.forEach { physId -> discoveredIds.add(physId) }
            }
        }
        // Probe common Xiaomi HyperOS auxiliary physical camera IDs (20=UW, 21=Tele, 22=Front UW)
        listOf("0", "1", "2", "3", "4", "20", "21", "22").forEach { probeId ->
            runCatching {
                cameraManager.getCameraCharacteristics(probeId)
                discoveredIds.add(probeId)
            }
        }

        val result = mutableListOf<CameraLensInfo>()
        for (id in discoveredIds) {
            val info = runCatching { inspectCamera(id) }.getOrNull() ?: continue
            result.add(info)
        }

        // Deduplicate by (isFront, focalLength rounded) preferring sensors with OIS & higher 4K fps
        return result
            .sortedWith(
                compareBy<CameraLensInfo> { it.isFront }
                    .thenBy { it.equivalent35mm }
                    .thenByDescending { it.supports4k60 }
                    .thenByDescending { it.supportsOis }
            )
            .distinctBy { "${it.isFront}_${it.equivalent35mm}" }
    }

    private fun inspectCamera(cameraId: String): CameraLensInfo {
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        val facing = chars.get(CameraCharacteristics.LENS_FACING)
        val isFront = facing == CameraCharacteristics.LENS_FACING_FRONT

        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val focalMm = focalLengths?.firstOrNull() ?: 5.8f
        val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val sensorWidth = sensorSize?.width ?: 9.6f
        val eq35mm = ((36.0f / sensorWidth) * focalMm).toInt().coerceIn(12, 120)

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?: intArrayOf()
        val supportsOis = oisModes.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON)

        val eisModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?: intArrayOf()
        val supportsEis = eisModes.any {
            it == CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON ||
                it == CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
        }

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val videoSizes = map?.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        val has4k = videoSizes.any { it.width >= 3840 && it.height >= 2160 }
        val maxVideoSize = videoSizes.maxByOrNull { it.width * it.height } ?: Size(3840, 2160)

        val minFrameDuration4k = if (has4k) {
            runCatching {
                map?.getOutputMinFrameDuration(MediaRecorder::class.java, Size(3840, 2160)) ?: 0L
            }.getOrDefault(0L)
        } else 0L

        val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: emptyArray()
        val maxReportedFps = fpsRanges.maxOfOrNull { it.upper } ?: 30
        val max4kFps = when {
            !has4k -> 30
            minFrameDuration4k in 1..18_000_000L && maxReportedFps >= 60 -> 60
            maxReportedFps >= 60 && minFrameDuration4k == 0L -> 60
            else -> 30
        }

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val supportsRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) &&
            (map?.outputFormats?.contains(ImageFormat.RAW_SENSOR) == true)

        val drNames = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val drProfiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
            val supported = drProfiles?.supportedProfiles.orEmpty()
            if (supported.contains(DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM) ||
                supported.contains(DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF)
            ) drNames.add("Dolby Vision 10-bit")
            if (supported.contains(DynamicRangeProfiles.HDR10_PLUS)) drNames.add("HDR10+")
            if (supported.contains(DynamicRangeProfiles.HLG10)) drNames.add("HLG10")
            if (supported.contains(DynamicRangeProfiles.HDR10)) drNames.add("HDR10")
        }
        if (drNames.isEmpty()) drNames.add("SDR 8-bit / GLSL 10-bit LOG")

        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            ?: Range(50, 3200)
        val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            ?: Range(42_000L, 1_000_000_000L)
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 10.0f

        val label = when {
            isFront && eq35mm <= 21 -> "0.6x Front"
            isFront -> "1x Front"
            eq35mm <= 18 -> "0.6x"
            eq35mm in 19..34 -> "1x"
            eq35mm in 35..65 -> "2x"
            else -> "${(eq35mm / 25.0f).toInt()}x"
        }

        return CameraLensInfo(
            cameraId = cameraId,
            label = label,
            focalLengthMm = focalMm,
            equivalent35mm = eq35mm,
            isFront = isFront,
            supportsOis = supportsOis,
            supportsEis = supportsEis,
            supports4k60 = max4kFps >= 60,
            max4kFps = max4kFps,
            supportsRaw = supportsRaw,
            supportedDynamicRanges = drNames,
            isoRange = isoRange,
            exposureTimeRangeNs = expRange,
            minFocusDistance = minFocus,
            maxVideoSize = maxVideoSize
        )
    }
}
