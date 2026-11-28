package com.civiprocam.xiaomi14civi.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.view.Surface
import com.civiprocam.xiaomi14civi.model.CameraLensInfo
import com.civiprocam.xiaomi14civi.model.ProManualState
import com.civiprocam.xiaomi14civi.video.GlVideoPipeline
import com.civiprocam.xiaomi14civi.video.HdrVideoRecorder
import com.civiprocam.xiaomi14civi.video.RawVideoRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Core Camera2 engine engineered for Xiaomi 14 Civi:
 * - Simultaneous OIS + EIS (`LENS_OPTICAL_STABILIZATION_MODE_ON` + `CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION`)
 * - 4K 60fps across all sensors that expose 60fps (with automatic graceful 30fps fallback)
 * - Live mid-recording lens switching via GlVideoPipeline (MediaCodec never closes)
 * - Full manual Pro Video controls (ISO, Shutter, Focus, Kelvin WB, EV, Smooth Rack Focus)
 * - RAW DNG burst / CinemaDNG video stream
 */
class Camera2ProEngine(
    private val context: Context,
    private val glPipeline: GlVideoPipeline,
    private val hdrRecorder: HdrVideoRecorder,
    private val rawRecorder: RawVideoRecorder
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val cameraThread = HandlerThread("CiviProCam-Camera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val sessionExecutor = Executors.newSingleThreadExecutor()

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var rawImageReader: ImageReader? = null
    private var currentLens: CameraLensInfo? = null
    private var activeInputSurface: Surface? = null
    private var lastCaptureResult: TotalCaptureResult? = null

    @SuppressLint("MissingPermission")
    fun openLens(
        lens: CameraLensInfo,
        glInputSurface: Surface,
        proState: ProManualState,
        enableRawStream: Boolean = false,
        dynamicRangeProfile: Long = 1L,
        onOpened: (String) -> Unit = {}
    ) {
        activeInputSurface = glInputSurface
        currentLens = lens
        glPipeline.isLensSwitching.set(true)

        closeCurrentCameraOnly()

        cameraManager.openCamera(
            lens.cameraId,
            object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createProSession(camera, lens, glInputSurface, proState, enableRawStream, dynamicRangeProfile)
                    glPipeline.isLensSwitching.set(false)
                    val stab = when {
                        lens.supportsOis && lens.supportsEis && proState.dualOisEisEnabled -> "OIS + EIS"
                        lens.supportsEis && proState.dualOisEisEnabled -> "EIS Only"
                        lens.supportsOis -> "OIS Only"
                        else -> "Stabilization Off"
                    }
                    onOpened(stab)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    glPipeline.isLensSwitching.set(false)
                }
            },
            cameraHandler
        )
    }

    private fun createProSession(
        camera: CameraDevice,
        lens: CameraLensInfo,
        glInputSurface: Surface,
        proState: ProManualState,
        enableRawStream: Boolean,
        dynamicRangeProfile: Long
    ) {
        val configs = mutableListOf<OutputConfiguration>()
        val glConfig = OutputConfiguration(glInputSurface).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && dynamicRangeProfile > 1L) {
                setDynamicRangeProfile(dynamicRangeProfile)
            }
        }
        configs.add(glConfig)

        rawImageReader?.close()
        rawImageReader = null
        if (enableRawStream && lens.supportsRaw) {
            val chars = cameraManager.getCameraCharacteristics(lens.cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSize = map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width * it.height }
            if (rawSize != null) {
                val reader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 6)
                reader.setOnImageAvailableListener({ r ->
                    val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                    val res = lastCaptureResult
                    if (res != null && rawRecorder.isRecording) {
                        rawRecorder.submitFrame(img, res)
                    } else {
                        img.close()
                    }
                }, cameraHandler)
                rawImageReader = reader
                configs.add(OutputConfiguration(reader.surface))
            }
        }

        val sessionConfig = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            configs,
            sessionExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(glInputSurface)
                        rawImageReader?.surface?.let { addTarget(it) }
                    }
                    previewBuilder = builder
                    applyProParameters(builder, lens, proState)
                    session.setRepeatingRequest(
                        builder.build(),
                        object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                result: TotalCaptureResult
                            ) {
                                lastCaptureResult = result
                            }
                        },
                        cameraHandler
                    )
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {}
            }
        )
        camera.createCaptureSession(sessionConfig)
    }

    fun updateProParameters(proState: ProManualState) {
        val builder = previewBuilder ?: return
        val lens = currentLens ?: return
        val session = captureSession ?: return
        applyProParameters(builder, lens, proState)
        runCatching { session.setRepeatingRequest(builder.build(), null, cameraHandler) }
    }

    /**
     * Smooth Cinema Rack Focus pull from Point A to Point B (Xiaomi Flagship Movie Mode).
     */
    fun animateRackFocus(scope: CoroutineScope, fromDiopters: Float, toDiopters: Float, durationMs: Long = 1500L) {
        scope.launch {
            val steps = 45
            val stepDelay = durationMs / steps
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val eased = t * t * (3f - 2f * t) // Smoothstep
                val curFocus = fromDiopters + (toDiopters - fromDiopters) * eased
                val builder = previewBuilder ?: break
                val session = captureSession ?: break
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, curFocus)
                runCatching { session.setRepeatingRequest(builder.build(), null, cameraHandler) }
                delay(stepDelay)
            }
        }
    }

    private fun applyProParameters(
        builder: CaptureRequest.Builder,
        lens: CameraLensInfo,
        pro: ProManualState
    ) {
        val targetFps = pro.targetFps.coerceAtMost(lens.max4kFps)
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(targetFps, targetFps))

        // Dual OIS + EIS Simultaneous Stabilization
        if (pro.dualOisEisEnabled) {
            if (lens.supportsOis) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }
            if (lens.supportsEis) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                    } else {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    }
                )
            }
        } else {
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }

        // Manual ISO & Shutter Speed
        if (pro.manualExposureEnabled) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            val clampedIso = pro.iso.coerceIn(lens.isoRange.lower, lens.isoRange.upper)
            val clampedExp = pro.shutterNs.coerceIn(lens.exposureTimeRangeNs.lower, lens.exposureTimeRangeNs.upper)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, clampedIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExp)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, pro.evCompensation)
        }

        // Manual Focus
        if (pro.manualFocusEnabled) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                pro.focusDistanceDiopters.coerceIn(0f, lens.minFocusDistance)
            )
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }

        // Manual White Balance (Kelvin -> RGGB Channel Gains)
        if (pro.manualWbEnabled) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinToRggb(pro.whiteBalanceKelvin))
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        }
    }

    private fun kelvinToRggb(kelvin: Int): RggbChannelVector {
        val t = (kelvin.coerceIn(2000, 8000) / 100.0).toFloat()
        val rGain = (1.0f + (t - 50f) * 0.018f).coerceIn(0.8f, 2.5f)
        val bGain = (1.0f - (t - 50f) * 0.022f).coerceIn(0.8f, 2.6f)
        return RggbChannelVector(rGain, 1.0f, 1.0f, bGain)
    }

    private fun closeCurrentCameraOnly() {
        runCatching { captureSession?.close() }
        runCatching { cameraDevice?.close() }
        captureSession = null
        cameraDevice = null
    }

    fun release() {
        closeCurrentCameraOnly()
        rawImageReader?.close()
        cameraThread.quitSafely()
    }
}
