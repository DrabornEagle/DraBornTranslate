// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import com.gametranslator.gametranslator_mobile.core.PackKey
import java.util.Locale

internal object LiveLanguage {
    val properNames = listOf("Vice City", "Port Gellhorn", "Leonida Keys", "Mount Kalaga", "Grassrivers",
        "Ambrosia", "Leonida", "Jason Duval", "Lucia Caminos", "Raul Bautista", "Boobie Ike", "Dre'Quan Priest",
        "Cal Hampton", "Brian Heder", "Real Dimez", "Dre'Quan", "Raul", "Lucia", "Jason")

    private val apostrophes = Regex("[’‘ʼ]")
    private val corrections = mapOf(
        "whats" to "what's", "dont" to "don't", "wont" to "won't", "cant" to "can't", "thats" to "that's",
        "youre" to "you're", "aint" to "ain't", "isnt" to "isn't", "didnt" to "didn't", "couldnt" to "couldn't",
        "ive" to "i've", "youve" to "you've", "weve" to "we've",
    )
    private val contraction = Regex("\\b(" + corrections.keys.joinToString("|") + ")\\b", RegexOption.IGNORE_CASE)
    private val splitNegation = Regex("\\b([a-z]+) (n t|nt)\\b", RegexOption.IGNORE_CASE)
    private val separatedT = Regex("\\b(doesn|don|isn|didn|couldn|shouldn|wouldn|wasn|weren|ain|can|won|haven|hasn|hadn) t\\b",
        RegexOption.IGNORE_CASE)
    private val knownNames = Regex("\\b(" + properNames.joinToString("|") {
        it.split("\'").joinToString("['’ ]?") { name -> Regex.escape(name) }
    } + ")\\b", RegexOption.IGNORE_CASE)
    private val namesByKey = properNames.associateBy { it.lowercase(Locale.US).replace("'", "").replace(" ", "") }
    private val effects = setOf("music", "applause", "laughter", "inaudible", "foreign language", "silence",
        "background music", "upbeat music", "no audio", "sound effects")
    private val plainTokens = Regex("\\s+")
    private val undecoded = Regex("""<unk>|\[unk\]|\[inaudible\]|\uFFFD""", RegexOption.IGNORE_CASE)
    private val conflictingDeterminers = Regex(
        """\b(?:a|an) (?:all|any|the|this|these|those|my|your|our|their|his|her|its)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun key(text: String): String = PackKey.canon(text.replace(apostrophes, "'")).split(' ').filter(String::isNotEmpty)
        .joinToString(" ")

    fun spokenSpelling(text: String): String {
        return repairContractions(text.lowercase(Locale.US))
    }

    private fun repairContractions(text: String): String =
        contraction.replace(text.replace(apostrophes, "'").replace(splitNegation, "$1n't").replace(separatedT, "$1't")) { match ->
            val replacement = corrections.getValue(match.value.lowercase(Locale.US))
            replacement.replaceFirstChar { if (match.value.first().isUpperCase()) it.uppercaseChar() else it }
        }

    fun matchingKey(text: String): String {
        val english = spokenSpelling(text)
            .replace(Regex("\\b(can't|cannot)\\b"), "can not")
            .replace(Regex("\\bwon't\\b"), "will not")
            .replace("n't", " not").replace("'re", " are").replace("'ve", " have")
            .replace("'m", " am").replace("'ll", " will")
            .replace(Regex("\\bgonna\\b"), "going to").replace(Regex("\\bgotta\\b"), "got to")
            .replace(Regex("\\bwanna\\b"), "want to")
        return key(english)
    }

    fun clean(raw: String): String? {
        val flat = raw.trim().replace(plainTokens, " ").replace(apostrophes, "'")
        if (flat.length < 2 || flat.length > 360 || flat.none(Char::isLetter) ||
            flat.startsWith('[') || flat.startsWith('(') || '♪' in flat || '♫' in flat) return null
        val words = key(flat).split(' ')
        if (words.joinToString(" ") in effects || (words.size >= 4 && words.toSet().size == 1)) return null
        val lowercase = if (flat.none(Char::isLowerCase)) flat.lowercase(Locale.US) else flat
        val named = knownNames.replace(lowercase) { match ->
            namesByKey[match.value.lowercase(Locale.US).replace("'", "").replace(" ", "")] ?: match.value
        }
        return repairContractions(named).replaceFirstChar { it.titlecase(Locale.US) }
    }

    fun needsSpeechReview(text: String) = undecoded.containsMatchIn(text) || conflictingDeterminers.containsMatchIn(text)

    fun corroboratedSpeech(streaming: String, checked: String): String? {
        val candidate = clean(checked)?.takeUnless(::needsSpeechReview) ?: return null
        val heard = matchingKey(streaming)
        val verified = matchingKey(candidate)
        if (heard == verified) return candidate
        // Keep an independent decode only when it still describes the same utterance.
        val words = heard.split(' ').filter { it.length >= 3 }.toSet()
        val revised = verified.split(' ').filter { it.length >= 3 }.toSet()
        val shared = words.intersect(revised).size
        return candidate.takeIf { shared >= 2 && shared * 2 >= maxOf(words.size, revised.size) }
    }

    fun tokenKeys(canon: String): IntArray = canon.split(' ').filter(String::isNotEmpty).map { word ->
        word.toByteArray(Charsets.UTF_8).fold(0x811C9DC5.toInt()) { hash, byte ->
            (hash xor (byte.toInt() and 255)) * 0x01000193
        }
    }.toIntArray()
}
