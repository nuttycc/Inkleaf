package com.exio.inkleaf.data

import android.graphics.Bitmap
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val BLOCK = 32

internal fun luminance(argb: Int): Int =
    (77 * ((argb ushr 16) and 255) + 150 * ((argb ushr 8) and 255) + 29 * (argb and 255) + 128) ushr 8

/** One confidence value per source block. Interpolate between block centres, including at seams. */
internal class ScreenToneMask private constructor(width: Int, height: Int) {
    private val columns = (width + BLOCK - 1) / BLOCK
    private val rows = (height + BLOCK - 1) / BLOCK
    private val weights = FloatArray(columns * rows)

    fun covers(top: Int, count: Int): Boolean {
        // Include both neighbours that can contribute to the interpolated weight.
        val first = maxOf(0, top / BLOCK - 1) * columns
        val end = minOf(rows, (top + count - 1) / BLOCK + 2) * columns
        for (i in first until end) if (weights[i] > 0f) return true
        return false
    }

    fun weight(x: Int, y: Int): Float {
        val u = ((x + 0.5f) / BLOCK - 0.5f).coerceIn(0f, columns - 1f)
        val v = ((y + 0.5f) / BLOCK - 0.5f).coerceIn(0f, rows - 1f)
        val left = u.toInt()
        val right = minOf(left + 1, columns - 1)
        val top = v.toInt() * columns
        val bottom = minOf(top + columns, weights.size - columns)
        val dx = u - left
        val dy = v - v.toInt()
        val a = weights[top + left] * (1 - dx) + weights[top + right] * dx
        val b = weights[bottom + left] * (1 - dx) + weights[bottom + right] * dx
        return a * (1 - dy) + b * dy
    }

    companion object {
        suspend fun detect(source: Bitmap, scale: Float): ScreenToneMask? {
            val width = source.width
            val height = source.height
            if (width < BLOCK || height < BLOCK) return null
            val mask = ScreenToneMask(width, height)
            val strip = IntArray(width * BLOCK)
            val residual = IntArray(BLOCK * BLOCK)
            for (row in 0 until mask.rows) {
                currentCoroutineContext().ensureActive()
                val y = minOf(row * BLOCK, height - BLOCK)
                source.getPixels(strip, 0, width, 0, y, width, BLOCK)
                for (i in strip.indices) strip[i] = luminance(strip[i])
                for (column in 0 until mask.columns) {
                    val x = minOf(column * BLOCK, width - BLOCK)
                    mask.weights[row * mask.columns + column] =
                        confidence(strip, width, x, residual, scale)
                }
            }
            return mask.takeIf { it.weights.any { value -> value > 0f } }
        }
    }
}

private fun confidence(luma: IntArray, width: Int, x: Int, residual: IntArray, scale: Float): Float {
    var sum = 0
    var squares = 0
    var xx = 0
    var yy = 0
    var xy = 0
    for (y in 0 until BLOCK) {
        for (i in 0 until BLOCK) {
            val p = y * width + x + i
            val value = luma[p]
            sum += value
            squares += value * value
            // Subtract a local low-pass estimate; a gradient alone is not a periodic texture.
            if (i in 1 until BLOCK - 1 && y in 1 until BLOCK - 1) {
                val dx = luma[p + 1] - luma[p - 1]
                val dy = luma[p + width] - luma[p - width]
                xx += dx * dx
                yy += dy * dy
                xy += dx * dy
                residual[y * BLOCK + i] =
                    4 * value - luma[p - 1] - luma[p + 1] - luma[p - width] - luma[p + width]
            }
        }
    }
    val count = BLOCK * BLOCK
    if (squares - sum.toLong() * sum / count < 64 * count) return 0f
    // Diagonal hatching can have periodic peaks on *both* axes. Reject a single dominant
    // direction (structure tensor coherence > 0.9), even if those peaks look like a screen.
    val total = (xx + yy).toDouble()
    val difference = (xx - yy).toDouble()
    if (difference * difference + 4.0 * xy * xy > 0.81 * total * total) return 0f
    val horizontal = periodicity(residual, 1, BLOCK) ?: return 0f
    val vertical = periodicity(residual, BLOCK, 1) ?: return 0f
    val period = minOf(horizontal.lag, vertical.lag) * scale
    return when {
        period > 2.2f -> 0f
        period <= 1.6f && minOf(horizontal.correlation, vertical.correlation) >= 0.75f -> 1f
        else -> 0.5f
    }
}

private class Peak(val lag: Int, val correlation: Float)

/** Sample across phases rather than always reading the same row of a repeating four-pixel tile. */
private fun periodicity(values: IntArray, step: Int, line: Int): Peak? {
    var prior = 0f
    var rising = false
    var trough = false
    for (lag in 1..9) {
        var product = 0
        var first = 0
        var second = 0
        for (j in 1 until BLOCK - 1 step 5) {
            var index = j * line + step
            repeat(BLOCK - 2 - lag) {
                val a = values[index]
                val b = values[index + lag * step]
                product += a * b
                first += a * a
                second += b * b
                index += step
            }
        }
        val energy = sqrt(first.toDouble() * second)
        val correlation = if (energy > 0.0) (product / energy).toFloat() else 0f
        // The first positive peak after a trough avoids locking onto a harmonic or a long edge.
        if (lag >= 3 && trough && rising && prior >= 0.55f && correlation <= prior) {
            return Peak(lag - 1, prior)
        }
        if (correlation < 0f) trough = true
        rising = correlation > prior
        prior = correlation
    }
    return null
}
