// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import kotlin.math.abs

/** Smooth transitions in a crop with visible edges are evidence of soft focus. */
internal fun cameraHasSoftEdges(luma: ByteArray, width: Int, height: Int): Boolean {
    var edgeCount = 0
    var gradient = 0L
    var curvature = 0L
    val stride = maxOf(2, minOf(width, height) / 80)
    for (y in 1 until height - 1 step stride) {
        for (x in 1 until width - 1 step stride) {
            val at = y * width + x
            val left = luma[at - 1].toInt() and 255
            val right = luma[at + 1].toInt() and 255
            val above = luma[at - width].toInt() and 255
            val below = luma[at + width].toInt() and 255
            val dx = abs(right - left)
            val dy = abs(below - above)
            val edge = maxOf(dx, dy)
            if (edge < 8) continue
            val center = (luma[at].toInt() and 255) * 2
            edgeCount++
            gradient += edge
            curvature += if (dx >= dy) abs(center - left - right) else abs(center - above - below)
        }
    }
    val samples = (width / stride) * (height / stride)
    return edgeCount >= maxOf(12, samples / 100) && curvature * 4 < gradient
}
