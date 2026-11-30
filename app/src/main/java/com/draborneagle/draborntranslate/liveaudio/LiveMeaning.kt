// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import java.util.Locale

internal class LiveMeaning(private val source: String, preserveNames: Boolean = true) {
    private val key = LiveLanguage.key(source)
    private val numbers = writtenNumbers(source)
    private val names = if (preserveNames) knownNames.filter { wordIn(key, it) } else emptyList()
    private val directions = movement.findAll(key).map { it.groupValues[1] }.toSet()
    private val company = companions.findAll(source.lowercase(Locale.US)).map { it.groupValues[1] }.toSet()
    private val tentative = uncertainty.containsMatchIn(key)
    private val doubt = doubtInEnglish.containsMatchIn(key)
    private val negativeInstruction = key.startsWith("do not ") || key.startsWith("don t ") ||
        key.startsWith("never ") && !key.startsWith("never mind")

    fun accepts(candidate: String): Boolean {
        val translated = LiveLanguage.key(candidate)
        if (translated.isEmpty() || candidate.none(Char::isLetter) || unknown.containsMatchIn(candidate)) return false
        if (translated == key && key !in knownNames) return false
        if (numbers.isNotEmpty() && writtenNumbers(candidate) != numbers) return false
        if (names.any { !wordIn(translated, it) }) return false
        if ("left" in directions && !left.containsMatchIn(translated)) return false
        if ("right" in directions && !right.containsMatchIn(translated)) return false
        if (tentative && !turkishUncertainty.containsMatchIn(translated)) return false
        if (doubt && !turkishDoubt.containsMatchIn(translated)) return false
        if (company.any { !companionWords.getValue(it).containsMatchIn(translated) }) return false
        return !negativeInstruction || negative.containsMatchIn(candidate)
    }

    companion object {
        private val knownNames by lazy { LiveLanguage.properNames.map(LiveLanguage::key) }
        private val unknown = Regex("""<unk>|\[unk\]|\[inaudible\]|\uFFFD""", RegexOption.IGNORE_CASE)
        private val digits = Regex("""(?<![\p{L}\d])\d+(?:[.,:]\d+)*(?![\p{L}\d])""")
        private val movement = Regex("""\b(?:turn|go|head|take) (?:(?:to |the |a |first |second |third |sharp ){0,4})(left|right)\b""")
        private val companions = Regex(
            """\b(?:get(?:ting)? in|ride|riding|come|go|going|drive|driving|walk|leave)(?: [a-z]+){0,7} with (him|her|me|us|them|you)(?=[.!?,]|$| (?:today|tomorrow|now|here|there|then|again|alone|but|or|if|because|until|when|and)\b)""",
        )
        private val companionWords = mapOf(
            "me" to Regex("""\b(?:benimle|yan[ıi]mda)\b"""), "us" to Regex("""\b(?:bizimle|yan[ıi]m[ıi]zda)\b"""),
            "you" to Regex("""\b(?:seninle|sizinle|yan[ıi]nda|yan[ıi]n[ıi]zda)\b"""),
            "him" to Regex("""\b(?:onunla|onun yan[ıi]nda)\b"""), "her" to Regex("""\b(?:onunla|onun yan[ıi]nda)\b"""),
            "them" to Regex("""\b(?:onlarla|onlar[ıi]n yan[ıi]nda)\b"""),
        )
        private val uncertainty = Regex("""\b(?:maybe|perhaps|probably)\b""")
        private val turkishUncertainty = Regex(
            """\b(?:belki|galiba|san[ıi]r[ıi]m|san[ıi]yorum|muhtemelen|muhtemel|olası|ihtimal\p{L}*|olabilir\p{L}*|herhalde)\b""",
        )
        private val doubtInEnglish = Regex("""\b(?:i don t think|i do not think|i doubt|i m not sure|i am not sure)\b""")
        private val turkishDoubt = Regex("""\b(?:sanm\p{L}*|dusunm\p{L}*|emin degil\p{L}*|suphel\p{L}*|ihtimal verm\p{L}*)\b""")
        private val left = Regex("""\bsol(?:a|u|un|da|daki|dan)?\b""")
        private val right = Regex("""\bsag(?:a|[ıi]n?|da|daki|dan)?\b""")
        private val negative = Regex(
            """\b(?:değil\p{L}*|yok\p{L}*|sakın|asla|hayatta|yasak\p{L}*)\b|""" +
                """\b\p{L}{2,}m(?:[ae](?:y[ıiuü]n\p{L}*|d[ıiuü]\p{L}*|dan|den|s[ıi]n\p{L}*|y[ae]\p{L}*|z\p{L}*)?|[ıiuü]yor\p{L}*)\b""",
            RegexOption.IGNORE_CASE,
        )

        private fun wordIn(text: String, word: String): Boolean = " $word " in " $text "
        private fun writtenNumbers(text: String): List<String> = digits.findAll(text).map { match ->
            match.value.filter(Char::isDigit).trimStart('0').ifEmpty { "0" }
        }.sorted().toList()
    }
}
