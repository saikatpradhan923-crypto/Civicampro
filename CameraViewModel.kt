package com.civiprocam.xiaomi14civi.ui

import android.app.Application
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.civiprocam.xiaomi14civi.camera.Camera2ProEngine
import com.civiprocam.xiaomi14civi.camera.MultiLensController
import com.civiprocam.xiaomi14civi.model.AstroConfig
import com.civiprocam.xiaomi14civi.model.CameraLensInfo
import com.civiprocam.xiaomi14civi.model.CameraUiState
import com.civiprocam.xiaomi14civi.model.CaptureMode
import com.civiprocam.xiaomi14civi.model.ColorProfile
import com.civiprocam.xiaomi14civi.model.MasterLensPreset
import com.civiprocam.xiaomi14civi.model.ProManualState
import com.civiprocam.xiaomi14civi.model.StreetFocusZone
import com.civiprocam.xiaomi14civi.video.GlVideoPipeline
import com.civiprocam.xiaomi14civi.video.HdrVideoRecorder
import com.civiprocam.xiaomi14civi.video.RawVideoRecorder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val multiLensController = MultiLensController(application)
    val glPipeline = GlVideoPipeline()
    private val hdrRecorder = HdrVideoRecorder(application)
    private val rawRecorder = RawVideoRecorder(application)
    private val cameraEngine = Camera2ProEngine(application, glPipeline, hdrRecorder, rawRecorder)

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private var glInputSurface: Surface? = null
    private var timerJob: Job? = null

    init {
        val sensors = multiLensController.discoverAllSensors()
        val defaultMain = sensors.firstOrNull { !it.isFront && it.label == "1x" } ?: sensors.firstOrNull()
        _uiState.update {
            it.copy(
                lenses = sensors,
                activeLens = defaultMain,
                activeResolutionFpsBadge = if (defaultMain?.supports4k60 == true) "4K 60fps" else "4K 30fps"
            )
        }
    }

    fun onPreviewSurfaceReady(surface: Surface, width: Int, height: Int) {
        glInputSurface = glPipeline.initialize(surface, width, height)
        val lens = _uiState.value.activeLens ?: return
        openActiveLens(lens)
    }

    fun selectLens(lens: CameraLensInfo) {
        _uiState.update {
            it.copy(
                activeLens = lens,
                activeResolutionFpsBadge = "4K ${lens.max4kFps}fps",
                statusBanner = if (it.isRecording) "Switched to ${lens.label} mid-recording" else null
            )
        }
        openActiveLens(lens)
    }

    fun selectMode(mode: CaptureMode) {
        glPipeline.cinema239Matte = (mode == CaptureMode.CINEMA_239)
        glPipeline.starTrailsBlend = (mode == CaptureMode.ASTRO_VIDEO && _uiState.value.astroConfig.starTrailsEnabled)
        _uiState.update { it.copy(mode = mode, statusBanner = "Mode: ${mode.label}") }
        _uiState.value.activeLens?.let { openActiveLens(it) }
    }

    fun selectColorProfile(profile: ColorProfile) {
        glPipeline.colorProfile = profile
        _uiState.update {
            it.copy(
                colorProfile = profile,
                activeDynamicRangeLabel = profile.label
            )
        }
    }

    fun selectMasterLens(preset: MasterLensPreset) {
        _uiState.update { it.copy(masterLens = preset, statusBanner = "Master Lens: ${preset.label}") }
    }

    fun selectStreetZone(zone: StreetFocusZone) {
        updateProState { it.copy(manualFocusEnabled = true, focusDistanceDiopters = zone.diopters) }
        _uiState.update { it.copy(streetFocusZone = zone) }
    }

    fun updateProState(transform: (ProManualState) -> ProManualState) {
        val updated = transform(_uiState.value.proState)
        glPipeline.focusPeakingEnabled = updated.focusPeakingEnabled
        glPipeline.zebraEnabled = updated.zebraStripesEnabled
        _uiState.update { it.copy(proState = updated) }
        cameraEngine.updateProParameters(updated)
    }

    fun updateAstroConfig(transform: (AstroConfig) -> AstroConfig) {
        val updated = transform(_uiState.value.astroConfig)
        glPipeline.starTrailsBlend = updated.starTrailsEnabled
        _uiState.update { it.copy(astroConfig = updated) }
    }

    fun triggerRackFocus(toB: Boolean) {
        val pro = _uiState.value.proState
        val from = if (toB) pro.rackFocusPointA else pro.rackFocusPointB
        val to = if (toB) pro.rackFocusPointB else pro.rackFocusPointA
        cameraEngine.animateRackFocus(viewModelScope, from, to)
    }

    fun toggleRecordingOrCapture() {
        val state = _uiState.value
        if (state.isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        val state = _uiState.value
        val lens = state.activeLens ?: return
        val fps = state.proState.targetFps.coerceAtMost(lens.max4kFps)

        if (state.mode == CaptureMode.RAW_VIDEO) {
            _uiState.update { it.copy(isRecording = true, rawFramesCaptured = 0, statusBanner = "Recording CinemaDNG RAW...") }
        } else {
            val is10Bit = state.colorProfile.isLog ||
                state.colorProfile == ColorProfile.HDR_DOLBY_VISION ||
                state.colorProfile == ColorProfile.HDR10_PLUS ||
                state.colorProfile == ColorProfile.HLG_10BIT
            val encSurface = hdrRecorder.start(
                width = 3840,
                height = 2160,
                fps = fps,
                bitrateMbps = state.proState.bitrateMbps,
                is10Bit = is10Bit
            )
            glPipeline.attachEncoderSurface(encSurface)
            _uiState.update { it.copy(isRecording = true, recordingSeconds = 0L, statusBanner = "REC 4K ${fps}fps") }
        }

        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (_uiState.value.isRecording) {
                delay(1000)
                _uiState.update { it.copy(recordingSeconds = it.recordingSeconds + 1) }
            }
        }
    }

    private fun stopRecording() {
        timerJob?.cancel()
        if (_uiState.value.mode == CaptureMode.RAW_VIDEO) {
            val frames = rawRecorder.stopSession()
            _uiState.update { it.copy(isRecording = false, statusBanner = "Saved $frames RAW DNG frames") }
        } else {
            glPipeline.detachEncoderSurface()
            hdrRecorder.stop()
            _uiState.update { it.copy(isRecording = false, statusBanner = "Saved 4K Video to Movies/CiviProCam") }
        }
    }

    private fun openActiveLens(lens: CameraLensInfo) {
        val surface = glInputSurface ?: return
        val enableRaw = _uiState.value.mode == CaptureMode.RAW_VIDEO || _uiState.value.mode == CaptureMode.PHOTO_HDR_PP
        cameraEngine.openLens(
            lens = lens,
            glInputSurface = surface,
            proState = _uiState.value.proState,
            enableRawStream = enableRaw,
            onOpened = { stabBadge ->
                _uiState.update { it.copy(stabilizationBadge = stabBadge) }
            }
        )
    }

    override fun onCleared() {
        super.onCleared()
        cameraEngine.release()
        glPipeline.release()
    }
}
