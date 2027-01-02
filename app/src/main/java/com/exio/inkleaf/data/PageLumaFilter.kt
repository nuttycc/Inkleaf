package com.exio.inkleaf.data

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read each pixel once. Retain unmodified overlap even when sharpening the output in place. */
internal suspend fun Bitmap.forEachPageBand(
    filter: PageLumaFilter?,
    firstRow: Int = 0,
    endRow: Int = height,
    workers: Int = 1,
    consume: (pixels: IntArray, top: Int, rows: Int) -> Unit,
) {
    // Only unfiltered bands are independent. Split the existing scratch space across workers.
    require(filter == null || (firstRow == 0 && endRow == height && workers == 1))
    val band = minOf(endRow - firstRow, 96, (196608 / width / workers).coerceAtLeast(1))
    val margin = filter?.margin ?: 0
    val capacity = (band + 2 * margin) * width
    val input = IntArray(capacity)
    val output = if (filter != null) IntArray(band * width) else input
    val buffers = filter?.let { LumaBuffers(capacity, it.guided) }
    for (top in firstRow until endRow step band) {
        currentCoroutineContext().ensureActive()
        val rows = minOf(band, endRow - top)
        val above = minOf(margin, top)
        val below = minOf(margin, height - top - rows)
        // The last margin rows of the previous band are still at the front of input.
        getPixels(input, above * width, width, 0, top, width, rows + below)
        if (filter != null && buffers != null) {
            filter.apply(input, output, width, above + rows + below, top, above, rows, buffers)
            if (top + rows < height) {
                val end = (above + rows) * width
                input.copyInto(input, 0, end - margin * width, end)
            }
        }
        consume(output, top, rows)
    }
}

internal class LumaBuffers(size: Int, guided: Boolean) {
    val luma = FloatArray(size)
    val guide = FloatArray(size)
    val scratch = FloatArray(size)
    val filtered = FloatArray(size)
    val edges = FloatArray(size)
    val means = if (guided) Array(3) { FloatArray(size) } else emptyArray()
}

/** A pre-resize screen filter or a post-resize unsharp mask, both in 8-bit luma units. */
internal class PageLumaFilter(
    private val settings: PageProcessing,
    scale: Float = 1f,
    private val mask: ScreenToneMask? = null,
    private val sharpen: Boolean = false,
) {
    val guided = !sharpen && settings.descreen == Descreen.GUIDED
    private val sigma = when {
        sharpen -> settings.sharpenTenths / 10f
        guided -> 1f
        else -> minOf(settings.radius.toFloat(), 0.5f / scale)
    }
    private val guideKernel = gaussianKernel(1f)
    private val kernel = gaussianKernel(sigma)
    private val strength = (if (sharpen) settings.sharpenStrength else settings.descreenStrength) / 100f
    private val protection = settings.protection / 100f
    val margin = maxOf(guideKernel.size / 2 + 2, kernel.size / 2 + if (guided) 2 * settings.radius else 0)

    fun apply(
        input: IntArray,
        output: IntArray,
        width: Int,
        height: Int,
        top: Int,
        above: Int,
        rows: Int,
        buffers: LumaBuffers,
    ) = with(buffers) {
        if (mask != null && !mask.covers(top, rows)) {
            input.copyInto(output, 0, above * width, (above + rows) * width)
            return@with
        }
        val size = width * height
        for (i in 0 until size) luma[i] = luminance(input[i]).toFloat()
        if (guided || protection > 0f) {
            gaussian(luma, guide, scratch, width, height, guideKernel)
            if (protection > 0f) sobel(guide, edges, width, height)
        }
        if (guided) {
            guidedFilter(buffers, width, height, settings.radius, settings.descreenStrength)
        } else if (sigma == 1f && protection > 0f) {
            guide.copyInto(filtered, endIndex = size)
        } else {
            gaussian(luma, filtered, scratch, width, height, kernel)
        }
        for (y in 0 until rows) {
            for (x in 0 until width) {
                val dest = y * width + x
                val i = dest + above * width
                var delta = filtered[i] - luma[i]
                if (sharpen) delta = if (abs(delta) < 4f) 0f else -delta
                if (mask != null) delta *= mask.weight(x, top + y)
                if (abs(delta * strength) < 0.5f) {
                    output[dest] = input[i]
                    continue
                }
                var edge = 0f
                var low = luma[i]
                var high = low
                // A one-pixel dilation protects both sides of a stroke. Bound USM to local extrema.
                for (v in maxOf(0, y + above - 1)..minOf(height - 1, y + above + 1)) {
                    for (u in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                        val p = v * width + u
                        edge = maxOf(edge, edges[p])
                        if (sharpen) {
                            low = minOf(low, luma[p])
                            high = maxOf(high, luma[p])
                        }
                    }
                }
                delta *= strength * (1f - edge * protection)
                if (sharpen) delta = delta.coerceIn(low - luma[i], high - luma[i])
                output[dest] = shiftLuma(input[i], delta.roundToInt())
            }
        }
    }
}

private fun shiftLuma(pixel: Int, delta: Int): Int {
    val r = (((pixel ushr 16) and 255) + delta).coerceIn(0, 255)
    val g = (((pixel ushr 8) and 255) + delta).coerceIn(0, 255)
    val b = ((pixel and 255) + delta).coerceIn(0, 255)
    return (pixel and 0xff000000.toInt()) or (r shl 16) or (g shl 8) or b
}

private fun gaussianKernel(sigma: Float): FloatArray {
    val radius = ceil(2.5f * sigma).toInt()
    val weights = FloatArray(2 * radius + 1) { i ->
        val x = (i - radius) / sigma
        exp(-0.5f * x * x)
    }
    val sum = weights.sum()
    for (i in weights.indices) weights[i] /= sum
    return weights
}

private fun gaussian(
    source: FloatArray, dest: FloatArray, scratch: FloatArray,
    width: Int, height: Int, weights: FloatArray,
) {
    val radius = weights.size / 2
    for (y in 0 until height) {
        val start = y * width
        for (x in 0 until width) {
            var total = 0f
            for (k in weights.indices) {
                total += source[start + (x + k - radius).coerceIn(0, width - 1)] * weights[k]
            }
            scratch[start + x] = total
        }
    }
    dest.fill(0f, toIndex = width * height)
    for (y in 0 until height) {
        val start = y * width
        for (k in weights.indices) {
            val row = (y + k - radius).coerceIn(0, height - 1) * width
            val weight = weights[k]
            for (x in 0 until width) dest[start + x] += scratch[row + x] * weight
        }
    }
}

private fun sobel(guide: FloatArray, edges: FloatArray, width: Int, height: Int) {
    for (y in 0 until height) {
        val up = maxOf(0, y - 1) * width
        val down = minOf(height - 1, y + 1) * width
        val row = y * width
        for (x in 0 until width) {
            val l = maxOf(0, x - 1)
            val r = minOf(width - 1, x + 1)
            val gx = guide[up + r] - guide[up + l] + 2 * (guide[row + r] - guide[row + l]) +
                guide[down + r] - guide[down + l]
            val gy = guide[down + l] - guide[up + l] + 2 * (guide[down + x] - guide[up + x]) +
                guide[down + r] - guide[up + r]
            edges[row + x] = (((abs(gx) + abs(gy)) / 8f - 8f) / 24f).coerceIn(0f, 1f)
        }
    }
}

/** Local linear model q = mean(a) * I + mean(b), guided by the smoothed input I. */
private fun guidedFilter(b: LumaBuffers, width: Int, height: Int, radius: Int, strength: Int) {
    val (meanI, meanP, a) = b.means
    val intercept = b.filtered
    val size = width * height
    for (i in 0 until size) {
        meanI[i] = b.guide[i]
        meanP[i] = b.luma[i]
        a[i] = meanI[i] * meanP[i]
        intercept[i] = meanI[i] * meanI[i]
    }
    fun average(values: FloatArray) {
        boxPass(values, b.scratch, width, height, 1, width, radius)
        boxPass(b.scratch, values, height, width, width, 1, radius)
    }
    average(meanI)
    average(meanP)
    average(a)
    average(intercept)
    val noise = (5f + 0.15f * strength).roundToInt()
    val epsilon = noise * noise
    for (i in 0 until size) {
        val variance = maxOf(0f, intercept[i] - meanI[i] * meanI[i])
        a[i] = (a[i] - meanI[i] * meanP[i]) / (variance + epsilon)
        intercept[i] = meanP[i] - a[i] * meanI[i]
    }
    average(a)
    average(intercept)
    for (i in 0 until size) intercept[i] += a[i] * b.guide[i]
}

private fun boxPass(
    input: FloatArray, output: FloatArray, length: Int, lines: Int,
    stride: Int, pitch: Int, radius: Int,
) {
    val divisor = 2 * radius + 1f
    for (line in 0 until lines) {
        val start = line * pitch
        var sum = 0f
        for (i in -radius..radius) sum += input[start + i.coerceIn(0, length - 1) * stride]
        for (i in 0 until length) {
            output[start + i * stride] = sum / divisor
            sum += input[start + minOf(i + radius + 1, length - 1) * stride] -
                input[start + maxOf(0, i - radius) * stride]
        }
    }
}
