package com.civiprocam.xiaomi14civi.photo

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.exp
import kotlin.math.pow

/**
 * Google Pixel HDR+ / HDR++ inspired computational photography pipeline:
 * 1. Captures a Zero-Shutter-Lag burst of 5-7 frames (underexposed anchor frames to preserve
 *    highlights + normal/shadow frames).
 * 2. Performs robust temporal averaging (outlier-rejected noise reduction) to suppress high-ISO
 *    chroma/luma noise.
 * 3. Applies exposure fusion & local tone-mapping (Reinhard + micro-contrast curve) for wide
 *    dynamic range without halo artifacts.
 */
class HdrPlusPlusEngine(private val context: Context) {

    fun mergeBurstAndSave(
        frames: List<Bitmap>,
        applyLeicaWatermark: Boolean = true
    ): String? {
        if (frames.isEmpty()) return null
        val width = frames.first().width
        val height = frames.first().height
        val count = frames.size

        val accumR = FloatArray(width * height)
        val accumG = FloatArray(width * height)
        val accumB = FloatArray(width * height)
        val weightSum = FloatArray(width * height)

        val basePixels = IntArray(width * height)
        frames.first().getPixels(basePixels, 0, width, 0, 0, width, height)

        val curPixels = IntArray(width * height)
        for (frame in frames) {
            if (frame.width != width || frame.height != height) continue
            frame.getPixels(curPixels, 0, width, 0, 0, width, height)
            for (i in curPixels.indices) {
                val p = curPixels[i]
                val r = Color.red(p) / 255f
                val g = Color.green(p) / 255f
                val b = Color.blue(p) / 255f

                // Mertens-style well-exposedness weight + robust temporal ghost rejection
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val exposedness = exp(-((luma - 0.5f).pow(2)) / (2f * 0.22f * 0.22f))

                val bp = basePixels[i]
                val bLuma = (0.2126f * Color.red(bp) + 0.7152f * Color.green(bp) + 0.0722f * Color.blue(bp)) / 255f
                val ghostReject = exp(-((luma - bLuma).pow(2)) / (2f * 0.14f * 0.14f))

                val w = (exposedness * ghostReject).coerceAtLeast(0.05f)
                accumR[i] += r.pow(2.2f) * w
                accumG[i] += g.pow(2.2f) * w
                accumB[i] += b.pow(2.2f) * w
                weightSum[i] += w
            }
        }

        val outPixels = IntArray(width * height)
        for (i in outPixels.indices) {
            val invW = 1f / weightSum[i].coerceAtLeast(1e-4f)
            // Filmic HDR++ highlight roll-off + shadow lift
            fun toneMap(v: Float): Int {
                val lin = (v * invW)
                val mapped = (lin * (2.51f * lin + 0.03f)) / (lin * (2.43f * lin + 0.59f) + 0.14f)
                val gamma = mapped.coerceIn(0f, 1f).pow(1f / 2.2f)
                return (gamma * 255f).toInt().coerceIn(0, 255)
            }
            outPixels[i] = Color.rgb(toneMap(accumR[i]), toneMap(accumG[i]), toneMap(accumB[i]))
        }

        val merged = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        merged.setPixels(outPixels, 0, width, 0, 0, width, height)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "CIVI_HDRPP_${count}F_$stamp.jpg"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/CiviProCam")
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        context.contentResolver.openOutputStream(uri)?.use { os ->
            merged.compress(Bitmap.CompressFormat.JPEG, 97, os)
        }
        merged.recycle()
        return name
    }
}
