// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import com.draborneagle.draborntranslate.Gta6Profile
import java.util.Locale

internal class CameraSpeakers(names: Iterable<String>) {
    private val canonical = names.asSequence().flatMap { it.split('/').asSequence() }
        .map(String::trim).filter(String::isNotEmpty)
        .flatMap { sequenceOf(it, it.substringBefore(' ')) }
        .associateBy { it.lowercase(Locale.ROOT) }

    fun repair(text: String): String {
        val speaker = Gta6Profile.speakerName(text) ?: return text
        val key = speaker.lowercase(Locale.ROOT)
        val corrected = canonical[key] ?: canonical.entries.singleOrNull { (name, _) ->
            key.length in 4..24 && name.length == key.length && differsByOneGlyph(key, name)
        }?.value ?: return text
        return corrected + text.substring(speaker.length)
    }

    private fun differsByOneGlyph(first: String, second: String): Boolean {
        val changed = first.indices.singleOrNull { first[it] != second[it] } ?: return false
        val pair = "" + first[changed] + second[changed]
        return pair in OCR_PAIRS || pair.reversed() in OCR_PAIRS
    }

    private companion object { val OCR_PAIRS = setOf("do", "il", "mn", "ce") }
}
