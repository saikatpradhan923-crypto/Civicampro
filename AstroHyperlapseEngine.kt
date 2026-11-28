package com.civiprocam.xiaomi14civi.video

import android.graphics.Bitmap
import android.graphics.Color
import com.civiprocam.xiaomi14civi.model.AstroConfig
import kotlin.math.max

/**
 * Samsung-style Astro Hyperlapse Engine for Xiaomi 14 Civi.
 *
 * Because Xiaomi 14 Civi's Camera2 HAL caps individual manual exposures at ~1.0s on 3rd-party
 * apps, this engine stacks `stackFramesPerOutput` consecutive 1.0s exposures (effectively
 * simulating a 4s-16s long-exposure astro frame with dramatically lower thermal noise) and
 * optionally blends previous frames using a Star Trails lighten accumulator before encoding
 * each finished frame into a 4K 30fps MP4 hyperlapse.
 */
class AstroHyperlapseEngine {

    private var starTrailBuffer: IntArray? = null
    private var trailWidth = 0
    private var trailHeight = 0

    fun reset() {
        starTrailBuffer = null
        trailWidth = 0
        trailHeight = 0
    }

    fun processAstroStack(
        rawStack: List<Bitmap>,
        config: AstroConfig
    ): Bitmap? {
        if (rawStack.isEmpty()) return null
        val w = rawStack.first().width
        val h = rawStack.first().height
        val n = rawStack.size
        val sumR = IntArray(w * h)
        val sumG = IntArray(w * h)
        val sumB = IntArray(w * h)
        val tmp = IntArray(w * h)

        for (bmp in rawStack) {
            bmp.getPixels(tmp, 0, w, 0, 0, w, h)
            for (i in tmp.indices) {
                val p = tmp[i]
                sumR[i] += Color.red(p)
                sumG[i] += Color.green(p)
                sumB[i] += Color.blue(p)
            }
        }

        // Additive brightness gain (soft-clipped) to reveal Milky Way / faint stars
        val boost = (1.0f + (n - 1) * 0.35f).coerceAtMost(2.8f)
        val out = IntArray(w * h)
        for (i in out.indices) {
            val r = ((sumR[i].toFloat() / n) * boost).toInt().coerceIn(0, 255)
            val g = ((sumG[i].toFloat() / n) * boost).toInt().coerceIn(0, 255)
            val b = ((sumB[i].toFloat() / n) * boost).toInt().coerceIn(0, 255)
            out[i] = Color.rgb(r, g, b)
        }

        if (config.starTrailsEnabled) {
            if (starTrailBuffer == null || trailWidth != w || trailHeight != h) {
                starTrailBuffer = out.copyOf()
                trailWidth = w
                trailHeight = h
            } else {
                val buf = starTrailBuffer!!
                for (i in out.indices) {
                    val prev = buf[i]
                    val cur = out[i]
                    // Slight decay (0.985) creates realistic comet-like star trails
                    val r = max((Color.red(prev) * 0.985f).toInt(), Color.red(cur))
                    val g = max((Color.green(prev) * 0.985f).toInt(), Color.green(cur))
                    val b = max((Color.blue(prev) * 0.985f).toInt(), Color.blue(cur))
                    val blended = Color.rgb(r, g, b)
                    buf[i] = blended
                    out[i] = blended
                }
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(out, 0, w, 0, 0, w, h)
        }
    }
}
