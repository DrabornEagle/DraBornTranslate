// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import com.draborneagle.draborntranslate.GameTranslationPipeline
import com.draborneagle.draborntranslate.GameTranslatorEngine
import com.draborneagle.draborntranslate.TranslationInput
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
    private val contraction = Regex("\\b(" + corrections.keys.joinToString("|") + ")\\b")
    private val knownNames = Regex("\\b(" + properNames.joinToString("|") {
        it.split("\'").joinToString("['’ ]?") { name -> Regex.escape(name) }
    } + ")\\b", RegexOption.IGNORE_CASE)
    private val namesByKey = properNames.associateBy { it.lowercase(Locale.US).replace("'", "").replace(" ", "") }
    private val effects = setOf("music", "applause", "laughter", "inaudible", "foreign language", "silence",
        "background music", "upbeat music", "no audio", "sound effects")
    private val plainTokens = Regex("\\s+")

    fun key(text: String): String = PackKey.canon(text.replace(apostrophes, "'")).split(' ').filter(String::isNotEmpty)
        .joinToString(" ")

    fun spokenSpelling(text: String): String {
        val clean = text.lowercase(Locale.US).replace(apostrophes, "'")
            .replace(Regex("\\b([a-z]+) (n t|nt)\\b"), "$1n't")
        return contraction.replace(clean) { corrections.getValue(it.value) }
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
        return named.replaceFirstChar { it.titlecase(Locale.US) }
    }

    fun tokenKeys(canon: String): IntArray = canon.split(' ').filter(String::isNotEmpty).map { word ->
        word.toByteArray(Charsets.UTF_8).fold(0x811C9DC5.toInt()) { hash, byte ->
            (hash xor (byte.toInt() and 255)) * 0x01000193
        }
    }.toIntArray()

    fun similarity(a: String, b: String): Double = similarity(tokenKeys(a), tokenKeys(b))

    fun similarity(first: IntArray, second: IntArray): Double {
        if (first.isEmpty() || second.isEmpty()) return 0.0
        val shared = first.toSet().intersect(second.toSet()).size
        val firstSize = first.toSet().size
        val secondSize = second.toSet().size
        val row = IntArray(second.size + 1)
        for (i in first.indices) {
            var diagonal = 0
            for (j in second.indices) {
                val previous = row[j + 1]
                row[j + 1] = if (first[i] == second[j]) diagonal + 1 else maxOf(row[j], previous)
                diagonal = previous
            }
        }
        return .62 * (2.0 * row.last() / (first.size + second.size)) + .38 * (2.0 * shared / (firstSize + secondSize))
    }
}

internal class ContextTranslation(context: Context) {
    private val fallback = GameTranslationPipeline(packLookup = { null }) { english ->
        GameTranslatorEngine.consoleTranslation(context, english)
    }
    private val prior = ArrayDeque<String>()
    private val cache = object : LinkedHashMap<Pair<String?, String>, String>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String?, String>, String>?): Boolean = size > 128
    }

    fun remember(english: String) {
        if (prior.size == 3) prior.removeFirst()
        prior.addLast(english)
    }

    fun translate(english: String, scene: String?): String? {
        val text = LiveLanguage.matchingKey(english)
        val environment = LiveLanguage.key(listOfNotNull(scene, *prior.toTypedArray()).joinToString(" "))
        val police = Regex("\\b(police|cops|cop|sheriff|sirens|law|polis|chase)\\b").containsMatchIn(environment)
        val literalForest = Regex("\\b(forest|woodland|trees|trail|orman|ağaç)\\b").containsMatchIn(environment)
        val topical = contextualPhrases(text, police, literalForest)
        if (topical != null) return topical
        val adjusted = if (police) english.replace(Regex("\\b(?:the heat|five[- ]o)\\b", RegexOption.IGNORE_CASE), "the police")
            else english
        val previous = prior.lastOrNull()?.let(::spokenPunctuation)
        val input = spokenPunctuation(adjusted)
        val key = previous to input
        return cache[key] ?: fallback.translate(TranslationInput(input, previousSubtitle = previous)).text
            ?.trim()?.takeIf { it.isNotBlank() && it.any(Char::isLetter) }?.also { cache[key] = it }
    }

    private fun spokenPunctuation(text: String): String {
        if (text.lastOrNull() in listOf('.', '?', '!')) return text
        val question = Regex("^(?:do|does|did|can|could|would|will|should|is|are|were|where|why|when|how)\\s",
            RegexOption.IGNORE_CASE).containsMatchIn(text)
        return text + if (question) "?" else "."
    }

    private fun contextualPhrases(normal: String, police: Boolean, literalForest: Boolean): String? = when (normal) {
        "what s good", "what s up" -> "N’aber?"
        "you got my back", "do you have my back" -> "Arkamı kollayacaksın, değil mi?"
        "we got to lay low", "we gotta lay low" -> "Bir süre ortalıkta görünmemeliyiz."
        "he s a snitch" -> "O bir ispiyoncu."
        "get your ass in the car" -> "Atla şu arabaya!"
        "let s bounce" -> "Hadi gidelim."
        "do not bullshit me", "don t bullshit me" -> "Bana palavra sıkma."
        "we got heat on us", "we have heat on us" -> if (police) "Polis peşimize düştü." else null
        "this ain t worth the trouble", "this ai not worth the trouble" -> "Bunun için başımızı belaya sokmaya değmez."
        "we are not out of the woods yet" -> if (literalForest) null else "Henüz tehlikeyi atlatmadık."
        "you set me up" -> "Bana tuzak kurdun."
        "the coast is clear" -> if (police) "Ortalık temiz." else null
        else -> null
    }
}
