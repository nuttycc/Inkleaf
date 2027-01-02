package com.exio.inkleaf.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The caller owns this fresh software decode. Never edit a bitmap already published to the UI. */
internal suspend fun processPage(
    source: Bitmap,
    request: PageRenderRequest,
    originalLongSide: Int,
): Bitmap {
    val settings = request.processing ?: return source
    val fit = minOf(request.maxWidthPx.toFloat() / source.width, request.maxHeightPx.toFloat() / source.height)
    val decodedScale = maxOf(source.width, source.height).toFloat() / originalLongSide
    val scale = fit * decodedScale
    if (settings.restoreTexture && scale >= 1f) return source

    val width = (source.width * fit.coerceAtMost(1f)).roundToInt().coerceAtLeast(1)
    val height = (source.height * fit.coerceAtMost(1f)).roundToInt().coerceAtLeast(1)
    // Decoder sampling may have already folded the screen. Don't classify those artefacts as dots.
    val reliable = decodedScale >= 1f && minOf(source.width, source.height) >= 32
    val method = if (!reliable && settings.downsampling == Downsampling.AUTO) {
        Downsampling.AREA
    } else settings.downsamplingAt(scale)
    val filter = when {
        !settings.filtersInput -> null
        settings.descreen == Descreen.GUIDED -> PageLumaFilter(settings, fit)
        reliable -> ScreenToneMask.detect(source, scale)?.let { PageLumaFilter(settings, fit, it) }
        else -> null
    }
    val resizing = width != source.width || height != source.height
    if (!resizing && filter == null && !settings.sharpens) return source

    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    output.density = source.density
    try {
        when {
            !resizing -> copyBands(source, output, filter)
            method == Downsampling.SYSTEM -> systemResize(source, output, filter)
            else -> resample(source, output, method, filter)
        }
        if (settings.sharpens) copyBands(output, output, PageLumaFilter(settings, sharpen = true))
        return output
    } catch (failure: Throwable) {
        // A cancelled zoom or parameter change can immediately be followed by another decode.
        output.recycle()
        throw failure
    }
}

private suspend fun systemResize(source: Bitmap, output: Bitmap, filter: PageLumaFilter?) {
    val input = if (filter == null) source else {
        Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    }
    try {
        if (filter != null) copyBands(source, input, filter)
        val target = Rect(0, 0, output.width, output.height)
        Canvas(output).drawBitmap(input, null, target, Paint(Paint.FILTER_BITMAP_FLAG))
    } finally {
        if (input !== source) input.recycle()
    }
}

private suspend fun copyBands(input: Bitmap, output: Bitmap, filter: PageLumaFilter?) {
    input.forEachPageBand(filter) { pixels, top, rows ->
        output.setPixels(pixels, 0, output.width, 0, top, output.width, rows)
    }
}

/** Widen the kernel by the shrink factor and normalise the truncated support at the page edges. */
private class Taps(val start: Int, val weights: FloatArray) {
    val end = start + weights.size - 1
}

private fun kernels(input: Int, output: Int, method: Downsampling): Array<Taps> {
    val ratio = input.toDouble() / output
    val lobes = if (method == Downsampling.LANCZOS_3) 3 else 2
    return Array(output) { i ->
        if (input == output) return@Array Taps(i, floatArrayOf(1f))
        val left = i * ratio
        val right = (i + 1) * ratio
        val center = (left + right - 1.0) / 2.0
        val area = method == Downsampling.AREA
        val start = if (area) floor(left).toInt() else ceil(center - lobes * ratio).toInt().coerceAtLeast(0)
        val last = if (area) ceil(right).toInt() - 1 else floor(center + lobes * ratio).toInt()
        val weights = FloatArray(minOf(input - 1, last) - start + 1) { offset ->
            val pixel = start + offset
            if (area) {
                (minOf(right, pixel + 1.0) - maxOf(left, pixel.toDouble())).toFloat()
            } else {
                val x = PI * (pixel - center) / ratio
                if (x == 0.0) 1f else (sin(x) / x * sin(x / lobes) / (x / lobes)).toFloat()
            }
        }
        val sum = weights.sum()
        for (k in weights.indices) weights[k] /= sum
        Taps(start, weights)
    }
}

/** Keep only the horizontal rows needed by the current vertical kernel. Colours are premultiplied. */
private suspend fun resample(
    input: Bitmap,
    output: Bitmap,
    method: Downsampling,
    filter: PageLumaFilter?,
) {
    val horizontal = kernels(input.width, output.width, method)
    val vertical = kernels(input.height, output.height, method)
    // Partition by output row, including exactly the input rows each vertical kernel needs.
    // Neighbour filters share margins; keep those and the wider Lanczos rings single-owner.
    val workers = if (filter == null && method == Downsampling.AREA) {
        minOf(Runtime.getRuntime().availableProcessors(), input.height / 96, output.height).coerceAtLeast(1)
    } else 1
    val ringSize = vertical.maxOf { it.weights.size }
    if (workers == 1) {
        resampleRows(input, output, filter, horizontal, vertical, ringSize, 0, output.height, 1)
        return
    }
    coroutineScope {
        repeat(workers) { index ->
            launch {
                resampleRows(
                    input, output, null, horizontal, vertical, ringSize,
                    index * output.height / workers, (index + 1) * output.height / workers, workers,
                )
            }
        }
    }
}

private suspend fun resampleRows(
    input: Bitmap,
    output: Bitmap,
    filter: PageLumaFilter?,
    horizontal: Array<Taps>,
    vertical: Array<Taps>,
    ringSize: Int,
    first: Int,
    end: Int,
    workers: Int,
) {
    val ring = Array(ringSize) { FloatArray(4 * output.width) }
    val sum = FloatArray(4 * output.width)
    val result = IntArray(output.width)
    var destY = first
    input.forEachPageBand(filter, vertical[first].start, vertical[end - 1].end + 1, workers) { pixels, top, rows ->
        for (row in 0 until rows) {
            val y = top + row
            convolveRow(pixels, row * input.width, horizontal, ring[y % ring.size])
            while (destY < end && vertical[destY].end == y) {
                val taps = vertical[destY]
                sum.fill(0f)
                for (k in taps.weights.indices) {
                    val line = ring[(taps.start + k) % ring.size]
                    val weight = taps.weights[k]
                    for (i in sum.indices) sum[i] += line[i] * weight
                }
                for (x in result.indices) result[x] = toArgb(sum, 4 * x)
                synchronized(output) {
                    output.setPixels(result, 0, output.width, 0, destY++, output.width, 1)
                }
            }
        }
    }
}

private fun convolveRow(pixels: IntArray, start: Int, kernels: Array<Taps>, output: FloatArray) {
    for (x in kernels.indices) {
        val taps = kernels[x]
        var alpha = 0f
        var red = 0f
        var green = 0f
        var blue = 0f
        for (k in taps.weights.indices) {
            val color = pixels[start + taps.start + k]
            val weight = (color ushr 24) * taps.weights[k]
            alpha += weight
            red += ((color ushr 16) and 255) * weight
            green += ((color ushr 8) and 255) * weight
            blue += (color and 255) * weight
        }
        val i = 4 * x
        output[i] = alpha
        output[i + 1] = red
        output[i + 2] = green
        output[i + 3] = blue
    }
}

private fun toArgb(sum: FloatArray, i: Int): Int {
    val alpha = sum[i]
    if (alpha < 0.5f) return 0
    val a = minOf(255, alpha.roundToInt())
    val r = (sum[i + 1] / alpha).roundToInt().coerceIn(0, 255)
    val g = (sum[i + 2] / alpha).roundToInt().coerceIn(0, 255)
    val b = (sum[i + 3] / alpha).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}
