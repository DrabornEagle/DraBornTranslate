// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

internal object SpeechEvidence {
    fun audible(chance: Float, db: Float, floor: Float, continuing: Boolean): Boolean {
        if (db < -76f) return false
        val margin = db - floor
        return if (continuing) chance >= .25f || chance >= .16f && margin >= 4f
        else chance >= .48f || chance >= .30f && margin >= 2.5f || chance >= .23f && margin >= 8f
    }

    fun recognized(english: String?, probability: Float?, voiced: Int, strong: Int, peak: Float): Boolean {
        if (english.isNullOrBlank() || voiced < 2) return false
        val confidence = probability ?: .46f
        val multipleWords = ' ' in english
        return if (!multipleWords) confidence >= .54f && peak >= .44f || strong >= 2 && confidence >= .35f
        else voiced >= 3 && (strong >= 2 && confidence >= .30f || peak >= .42f && confidence >= .42f ||
            voiced >= 5 && peak >= .30f && confidence >= .60f)
    }

    fun mayUpdateMission(probability: Float?, strong: Int, peak: Float): Boolean =
        (probability ?: .50f) >= .52f && strong >= 2 && peak >= .52f
}

internal fun liveCaptionReadingMs(characters: Int): Long = (380L + characters * 22L).coerceIn(620, 1450)
