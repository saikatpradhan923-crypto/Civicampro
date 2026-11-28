package com.civiprocam.xiaomi14civi.model

import android.util.Range
import android.util.Size

enum class CaptureMode(val label: String) {
    PHOTO_HDR_PP("HDR++"),
    VIDEO_4K60("VIDEO"),
    PRO_VIDEO("PRO VID"),
    RAW_VIDEO("RAW VID"),
    ASTRO_VIDEO("ASTRO"),
    CINEMA_239("MOVIE"),
    STREET_FASTSHOT("STREET"),
    MASTER_PORTRAIT("MASTER")
}

enum class ColorProfile(val label: String, val lutId: Int, val isLog: Boolean = false) {
    LEICA_AUTHENTIC("Leica Auth", 0),
    LEICA_VIBRANT("Leica Vib", 1),
    LEICA_BW_HC("Leica B&W", 2),
    XIAOMI_10BIT_LOG("10-bit LOG", 3, isLog = true),
    LOG_WITH_REC709_PREVIEW("LOG + 709", 4, isLog = true),
    HDR_DOLBY_VISION("Dolby Vision", 5),
    HDR10_PLUS("HDR10+", 6),
    HLG_10BIT("HLG10", 7)
}

enum class MasterLensPreset(val label: String, val focalMm: Int, val zoomFactor: Float, val bokehStrength: Float) {
    WIDE_23MM("23mm", 23, 1.0f, 0.0f),
    DOC_35MM("35mm Doc", 35, 1.4f, 0.25f),
    SWIRLY_50MM("50mm Swirl", 50, 2.0f, 0.55f),
    PORTRAIT_75MM("75mm Port", 75, 3.0f, 0.72f),
    SOFT_90MM("90mm Soft", 90, 3.6f, 0.85f)
}

enum class StreetFocusZone(val label: String, val diopters: Float) {
    CLOSE_0_6M("0.6m", 1.66f),
    MID_1_2M("1.2m", 0.83f),
    GROUP_3M("3.0m", 0.33f),
    INFINITY("∞", 0.0f)
}

data class CameraLensInfo(
    val cameraId: String,
    val label: String,
    val focalLengthMm: Float,
    val equivalent35mm: Int,
    val isFront: Boolean,
    val supportsOis: Boolean,
    val supportsEis: Boolean,
    val supports4k60: Boolean,
    val max4kFps: Int,
    val supportsRaw: Boolean,
    val supportedDynamicRanges: List<String>,
    val isoRange: Range<Int>,
    val exposureTimeRangeNs: Range<Long>,
    val minFocusDistance: Float,
    val maxVideoSize: Size
)

data class ProManualState(
    val manualExposureEnabled: Boolean = false,
    val iso: Int = 200,
    val shutterNs: Long = 1_000_000_000L / 120L, // 180-deg shutter for 60fps
    val manualFocusEnabled: Boolean = false,
    val focusDistanceDiopters: Float = 0.0f,
    val manualWbEnabled: Boolean = false,
    val whiteBalanceKelvin: Int = 5600,
    val evCompensation: Int = 0,
    val focusPeakingEnabled: Boolean = true,
    val zebraStripesEnabled: Boolean = false,
    val histogramEnabled: Boolean = true,
    val bitrateMbps: Int = 100,
    val targetFps: Int = 60,
    val dualOisEisEnabled: Boolean = true,
    val horizonLockEnabled: Boolean = false,
    val rackFocusPointA: Float = 0.2f,
    val rackFocusPointB: Float = 2.5f
)

data class AstroConfig(
    val frameExposureSec: Float = 1.0f, // Capped dynamically to HAL max exposure
    val stackFramesPerOutput: Int = 4,  // Multi-frame temporal boost for 14 Civi's 1s Camera2 cap
    val intervalSec: Float = 5.0f,
    val starTrailsEnabled: Boolean = true,
    val outputFps: Int = 30
)

data class CameraUiState(
    val lenses: List<CameraLensInfo> = emptyList(),
    val activeLens: CameraLensInfo? = null,
    val mode: CaptureMode = CaptureMode.VIDEO_4K60,
    val colorProfile: ColorProfile = ColorProfile.LEICA_AUTHENTIC,
    val masterLens: MasterLensPreset = MasterLensPreset.WIDE_23MM,
    val streetFocusZone: StreetFocusZone = StreetFocusZone.MID_1_2M,
    val proState: ProManualState = ProManualState(),
    val astroConfig: AstroConfig = AstroConfig(),
    val isRecording: Boolean = false,
    val recordingSeconds: Long = 0L,
    val activeDynamicRangeLabel: String = "SDR 8-bit",
    val stabilizationBadge: String = "OIS + EIS",
    val activeResolutionFpsBadge: String = "4K 60fps",
    val rawFramesCaptured: Int = 0,
    val astroFramesCaptured: Int = 0,
    val statusBanner: String? = null,
    val watermarkEnabled: Boolean = true,
    val histogramBins: List<Float> = List(32) { 0.1f }
)
