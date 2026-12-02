// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import com.draborneagle.draborntranslate.Gta6Profile
import com.gametranslator.gametranslator_mobile.core.TextMatch

internal class CameraCaptionColors {
    private val colors = mutableMapOf(
        "jason" to 0xFF75E7FF.toInt(),
        "lucia" to 0xFFFF91C6.toInt(),
        "cal" to 0xFFFFCD78.toInt(),
        "boobie" to 0xFFB6ED91.toInt(),
        "brian" to 0xFFD3B2FF.toInt(),
        "raul" to 0xFFFFA38C.toInt(),
        "dre quan" to 0xFF9CB8FF.toInt(),
        "bae luxe" to 0xFFF3EF87.toInt(),
        "roxy" to 0xFFF7ABF5.toInt(),
    )
    private val usedColors = colors.values.toMutableSet()

    fun style(text: String): CharSequence {
        var result: SpannableString? = null
        var offset = 0
        for (line in text.splitToSequence('\n')) {
            val trimmed = line.trimStart()
            val name = Gta6Profile.speakerName(trimmed)?.trimEnd()
            if (name != null) {
                val start = offset + line.length - trimmed.length
                val styled = result ?: SpannableString(text).also { result = it }
                styled.setSpan(ForegroundColorSpan(color(name)), start, start + name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            offset += line.length + 1
        }
        return result ?: text
    }

    private fun color(name: String): Int {
        val localized = Gta6Profile.localizeSpeaker("$name:").removeSuffix(":")
        val label = TextMatch.normalize(localized)
        val key = aliases[label] ?: label
        return colors.getOrPut(key) {
            val hash = key.hashCode()
            val baseHue = Math.floorMod(hash, 360)
            val baseSaturation = Math.floorMod(hash ushr 9, 17)
            var attempt = 0
            var candidate: Int
            do {
                val hue = (baseHue + attempt * 137.5f) % 360f
                val saturation = .35f + ((baseSaturation + attempt) % 17) * .018f
                candidate = Color.HSVToColor(floatArrayOf(hue, saturation, 1f))
                attempt++
            } while (!usedColors.add(candidate))
            candidate
        }
    }

    private companion object {
        val aliases = mapOf(
            "jason duval" to "jason", "lucia caminos" to "lucia", "lucía" to "lucia", "lucía caminos" to "lucia",
            "cal hampton" to "cal", "boobie ike" to "boobie", "brian heder" to "brian",
            "raul bautista" to "raul", "raúl" to "raul", "raúl bautista" to "raul",
            "dre quan priest" to "dre quan", "drequan" to "dre quan", "drequan priest" to "dre quan",
            "baeluxe" to "bae luxe", "roxie" to "roxy",
        )
    }
}
