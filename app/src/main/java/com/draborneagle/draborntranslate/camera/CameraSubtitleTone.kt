// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

/** Expands the subtitle band's midtones and sharpens strokes before the OCR model sees them. */
internal fun cameraSubtitlePixels(luma: ByteArray, width: Int, height: Int): IntArray {
    val histogram = IntArray(256)
    for (index in luma.indices step 4) histogram[luma[index].toInt() and 255]++
    val samples = (luma.size + 3) / 4
    val black = percentile(histogram, samples * 5 / 100).coerceAtMost(179)
    val white = percentile(histogram, samples * 97 / 100).coerceAtLeast(black + 64)
    val curve = IntArray(256) { ((it - black) * 255 / (white - black)).coerceIn(0, 255) }
    val pixels = IntArray(luma.size)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val index = y * width + x
            val center = luma[index].toInt() and 255
            val value = if (y in 1 until height - 1 && x in 1 until width - 1) {
                val adjacent = (luma[index - 1].toInt() and 255) + (luma[index + 1].toInt() and 255) +
                    (luma[index - width].toInt() and 255) + (luma[index + width].toInt() and 255)
                (center + (center * 4 - adjacent) / 12).coerceIn(0, 255)
            } else center
            pixels[index] = cameraGray(curve[value])
        }
    }
    return pixels
}

internal fun cameraGray(value: Int) = 0xFF000000.toInt() or (value * 0x010101)

private fun percentile(histogram: IntArray, count: Int): Int {
    var seen = 0
    for (value in histogram.indices) {
        seen += histogram[value]
        if (seen > count) return value
    }
    return histogram.lastIndex
}
