// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import org.json.JSONArray
import org.json.JSONObject

internal enum class ClipArea(val label: String, val preset: FocusRegion, val origin: ClipOrigin) {
    SUBTITLE("Altyazı", FocusRegion(.10f, .68f, .90f, .96f), ClipOrigin.SUBTITLE),
    OBJECTIVE("Görev / Bildirim", FocusRegion(.02f, .04f, .65f, .34f), ClipOrigin.SCREEN),
    PHONE("Telefon / Menü", FocusRegion(.61f, .20f, .98f, .97f), ClipOrigin.SCREEN),
}

internal data class ClipOptions(
    val areas: Map<ClipArea, FocusRegion>,
    val audio: Boolean,
) {
    val usable: Boolean get() = audio || areas.isNotEmpty()

    fun encode(revision: Long): String {
        val positions = JSONObject()
        for ((area, region) in areas) {
            positions.put(area.name, JSONArray().put(region.left.toDouble()).put(region.top.toDouble())
                .put(region.right.toDouble()).put(region.bottom.toDouble()))
        }
        return JSONObject().put("revision", revision).put("audio", audio).put("positions", positions).toString()
    }

    companion object {
        val automatic = ClipOptions(mapOf(ClipArea.SUBTITLE to ClipArea.SUBTITLE.preset), audio = true)

        fun decode(raw: String?): ClipConfiguration {
            val result = runCatching {
                val json = JSONObject(checkNotNull(raw))
                val positions = json.getJSONObject("positions")
                val areas = ClipArea.entries.mapNotNull { area ->
                    val values = positions.optJSONArray(area.name) ?: return@mapNotNull null
                    val l = values.getDouble(0).toFloat()
                    val t = values.getDouble(1).toFloat()
                    val r = values.getDouble(2).toFloat()
                    val b = values.getDouble(3).toFloat()
                    if (l !in 0f..1f || t !in 0f..1f || r !in 0f..1f || b !in 0f..1f ||
                        r - l < .025f || b - t < .025f) return@mapNotNull null
                    area to FocusRegion(l, t, r, b)
                }.toMap()
                val options = ClipOptions(areas, json.getBoolean("audio"))
                require(options.usable)
                ClipConfiguration(json.getLong("revision").coerceAtLeast(0), options)
            }.getOrNull()
            return result ?: ClipConfiguration(0, automatic)
        }
    }
}

internal data class ClipConfiguration(val revision: Long, val options: ClipOptions)
