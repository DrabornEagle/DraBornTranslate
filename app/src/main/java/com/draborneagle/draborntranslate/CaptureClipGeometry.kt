// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import org.json.JSONArray
import kotlin.math.abs

/** A box in video coordinates, with each edge measured as a fraction of the frame. */
internal data class ClipBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val valid: Boolean get() = left in 0f..1f && top in 0f..1f &&
        right in 0f..1f && bottom in 0f..1f && right > left && bottom > top

    fun near(other: ClipBox): Boolean =
        abs(left - other.left) <= .065f && abs(top - other.top) <= .065f &&
            abs(right - other.right) <= .065f && abs(bottom - other.bottom) <= .065f

    fun between(other: ClipBox, amount: Float): ClipBox = ClipBox(
        left + (other.left - left) * amount, top + (other.top - top) * amount,
        right + (other.right - right) * amount, bottom + (other.bottom - bottom) * amount,
    )
}

internal data class ClipAnchor(val timeMs: Long, val box: ClipBox, val background: Int) {
    fun encode(): JSONArray = JSONArray().put(timeMs).put(box.left.toDouble()).put(box.top.toDouble())
        .put(box.right.toDouble()).put(box.bottom.toDouble()).put(background)

    companion object {
        fun decode(row: JSONArray): ClipAnchor? {
            val box = ClipBox(row.getDouble(1).toFloat(), row.getDouble(2).toFloat(),
                row.getDouble(3).toFloat(), row.getDouble(4).toFloat())
            return if (box.valid) ClipAnchor(row.getLong(0), box, row.getInt(5)) else null
        }

        fun sample(line: FocusText, width: Int, height: Int, timeMs: Long): ClipAnchor? {
            val box = ClipBox(line.box.left.toFloat() / width, line.box.top.toFloat() / height,
                line.box.right.toFloat() / width, line.box.bottom.toFloat() / height)
            return if (box.valid) ClipAnchor(timeMs, box, line.background) else null
        }
    }
}

internal object ClipGeometry {
    fun at(anchors: List<ClipAnchor>, position: Long): ClipAnchor? {
        if (anchors.isEmpty()) return null
        val match = anchors.binarySearchBy(position) { it.timeMs }
        if (match >= 0) return anchors[match]
        val next = -match - 1
        if (next == 0) return anchors.first()
        if (next == anchors.size) return anchors.last()
        val before = anchors[next - 1]
        val after = anchors[next]
        if (!before.box.near(after.box) || after.timeMs - before.timeMs > 1500) {
            return if (position - before.timeMs < after.timeMs - position) before else after
        }
        val amount = (position - before.timeMs).toFloat() / (after.timeMs - before.timeMs)
        return ClipAnchor(position, before.box.between(after.box, amount),
            if (amount < .5f) before.background else after.background)
    }
}
