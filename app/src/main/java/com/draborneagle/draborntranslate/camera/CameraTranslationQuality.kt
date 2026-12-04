// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import com.draborneagle.draborntranslate.Gta6Profile
import com.draborneagle.draborntranslate.liveaudio.LiveMeaning
import com.draborneagle.draborntranslate.normalizeTime
import com.gametranslator.gametranslator_mobile.core.TextMatch

/** Rejects changes to high-impact details before a camera result replaces the visible text. */
internal fun cameraTranslationMatches(source: String, turkish: String): Boolean =
    captionTranslationMatches(source, turkish, verifyQuestion = true)

internal fun captionTranslationMatches(source: String, turkish: String, verifyQuestion: Boolean): Boolean {
    val original = Gta6Profile.speakerName(source)?.let { source.substring(it.length + 1).trim() } ?: source
    val translation = Gta6Profile.speakerName(turkish)?.let { turkish.substring(it.length + 1).trim() } ?: turkish
    if (verifyQuestion && TextMatch.endsQuestion(original) != TextMatch.endsQuestion(translation)) return false
    if (LiveMeaning(original).accepts(translation)) return true
    val clock = normalizeTime(original)
    return clock != original && LiveMeaning(clock).accepts(translation)
}
