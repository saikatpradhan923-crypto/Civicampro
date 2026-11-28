package com.civiprocam.xiaomi14civi.video

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.Image
import android.os.Environment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * CinemaDNG RAW Video Recorder leveraging Xiaomi 14 Civi's UFS 4.0 storage bandwidth.
 * Captures 10-bit/12-bit RAW_SENSOR frames asynchronously into a DaVinci Resolve-compatible
 * CinemaDNG folder (`Movies/CiviProCam/RAW_<timestamp>/frame_000001.dng`).
 */
class RawVideoRecorder(private val context: Context) {

    private data class RawFramePacket(
        val index: Int,
        val image: Image,
        val result: CaptureResult
    )

    private var sessionDir: File? = null
    private var frameChannel: Channel<RawFramePacket>? = null
    private val frameCounter = AtomicInteger(0)
    @Volatile var isRecording: Boolean = false
        private set

    fun startSession(
        scope: CoroutineScope,
        characteristics: CameraCharacteristics,
        onFrameWritten: (Int) -> Unit
    ): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val baseDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
            "CiviProCam_RAW_$stamp"
        ).apply { mkdirs() }
        sessionDir = baseDir
        frameCounter.set(0)
        isRecording = true

        val ch = Channel<RawFramePacket>(capacity = 12)
        frameChannel = ch

        scope.launch(Dispatchers.IO) {
            for (packet in ch) {
                try {
                    val outFile = File(baseDir, "frame_%06d.dng".format(packet.index))
                    DngCreator(characteristics, packet.result).use { creator ->
                        FileOutputStream(outFile).use { fos ->
                            creator.writeImage(fos, packet.image)
                        }
                    }
                    onFrameWritten(packet.index)
                } catch (_: Throwable) {
                    // Drop frame gracefully if storage buffer saturates
                } finally {
                    packet.image.close()
                }
            }
        }
        return baseDir
    }

    fun submitFrame(image: Image, result: CaptureResult) {
        if (!isRecording) {
            image.close()
            return
        }
        val idx = frameCounter.incrementAndGet()
        val offered = frameChannel?.trySend(RawFramePacket(idx, image, result))?.isSuccess == true
        if (!offered) {
            image.close()
        }
    }

    fun stopSession(): Int {
        isRecording = false
        frameChannel?.close()
        frameChannel = null
        return frameCounter.get()
    }
}
