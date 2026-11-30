// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import com.draborneagle.draborntranslate.DialogueContext
import com.draborneagle.draborntranslate.GameTranslationPipeline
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

internal class ContextTranslation(private val mode: LiveMode, inference: (String, Int) -> String?) {
    private val fast = GameTranslationPipeline(packLookup = { null }) { inference(it, 1) }
    private val balanced = GameTranslationPipeline(packLookup = { null }) { inference(it, 2) }
    private val quality = GameTranslationPipeline(packLookup = { null }) { inference(it, 4) }
    private data class Line(val english: String, val endMs: Long)
    private data class Key(val previous: String?, val input: String, val reduced: Boolean)
    private val prior = ArrayDeque<Line>()
    private val cache = object : LinkedHashMap<Key, String>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, String>?): Boolean = size > 128
    }

    fun remember(english: String, endMs: Long) {
        if (prior.size == 3) prior.removeFirst()
        prior.addLast(Line(english, endMs))
    }

    fun translate(english: String, scene: String?, startMs: Long, backlog: Boolean = false): String? {
        val text = LiveLanguage.matchingKey(english)
        val recent = prior.filter { startMs - it.endMs <= 12_000L }
        val environment = LiveLanguage.key((listOfNotNull(scene) + recent.map(Line::english)).joinToString(" "))
        val police = policeTerms.containsMatchIn(environment)
        val literalForest = forestTerms.containsMatchIn(environment)
        val topical = contextualPhrases(text, police, literalForest)
        if (topical != null) return topical
        val adjusted = rewriteDialogue(english, police, prisonTerms.containsMatchIn(environment + " " + text))
        val input = spokenPunctuation(adjusted)
        val previous = recent.lastOrNull()?.english?.let(::spokenPunctuation)
            ?.takeIf { DialogueContext.mightNeedPrevious(input) }
        val reduced = mode == LiveMode.FAST || backlog
        val key = Key(previous, input, reduced)
        val pipeline = when {
            reduced -> fast
            mode == LiveMode.QUALITY -> quality
            else -> balanced
        }
        return cache[key] ?: pipeline.translate(TranslationInput(input, previousSubtitle = previous)).text
            ?.trim()?.takeIf { it.isNotBlank() && it.any(Char::isLetter) }?.also { cache[key] = it }
    }

    private fun spokenPunctuation(text: String): String {
        if (text.lastOrNull() in listOf('.', '?', '!')) return text
        return text + if (questionStart.containsMatchIn(text)) "?" else "."
    }

    private fun rewriteDialogue(text: String, police: Boolean, prison: Boolean): String {
        val plain = (if (police) text.replace(policeSlang, "the police") else text)
            .replace(chargedAnAmount, "made $1 pay ")
            .replace(alleyShortcut, "go through ")
            .replace(routeTurn, "turn back")
            .replace(beingWatched, "they are watching us")
        val words = if (prison) plain else plain.replace(securityGuard, "$1 security guard")
        return words.replaceFirstChar { if (text.first().isUpperCase()) it.uppercaseChar() else it }
    }

    private fun contextualPhrases(normal: String, police: Boolean, literalForest: Boolean): String? = when (normal) {
        "what s good", "what s up" -> "N’aber?"
        "you good", "are you good", "you all right", "are you all right", "you alright" -> "İyi misin?"
        "where you at", "where are you at" -> "Neredesin?"
        "what are you talking about", "what you talking about" -> "Ne diyorsun sen?"
        "you got my back", "do you have my back" -> "Arkamı kollayacaksın, değil mi?"
        "we got to lay low", "we gotta lay low" -> "Bir süre ortalıkta görünmemeliyiz."
        "he s a snitch" -> "O bir ispiyoncu."
        "get your ass in the car" -> "Atla şu arabaya!"
        "let s bounce" -> "Hadi gidelim."
        "hold up", "wait up", "hang on" -> "Bir dakika."
        "heads up", "look out" -> "Dikkat!"
        "get down" -> "Yere yat!"
        "back off" -> "Geri çekil!"
        "floor it" -> "Gaza bas!"
        "my bad" -> "Benim hatam."
        "i got to go", "i gotta go" -> "Gitmem lazım."
        "no way" -> "Yok artık!"
        "do not bullshit me", "don t bullshit me" -> "Bana palavra sıkma."
        "we got heat on us", "we have heat on us" -> if (police) "Polis peşimize düştü." else "Peşimizdeler."
        "this ain t worth the trouble", "this ai not worth the trouble", "this is not worth the trouble" ->
            "Bunun için başımızı belaya sokmaya değmez."
        "we are not out of the woods yet" -> if (literalForest) null else "Henüz tehlikeyi atlatmadık."
        "you set me up" -> "Bana tuzak kurdun."
        "the coast is clear" -> if (police) "Ortalık temiz." else null
        else -> null
    }

    companion object {
        private val policeTerms = Regex("\\b(police|cops|cop|sheriff|sirens|law|polis|chase)\\b")
        private val forestTerms = Regex("\\b(forest|woodland|trees|trail|orman|ağaç)\\b")
        private val prisonTerms = Regex("\\b(prison|jail|inmate|warden|cezaevi|hapishane|mahkum)\\b")
        private val policeSlang = Regex("\\b(?:five[- ]o|the heat(?= is (?:coming|after us|closing in)))\\b",
            RegexOption.IGNORE_CASE)
        private val chargedAnAmount = Regex(
            "\\bcharged (me|you|him|her|us|them) (?=(?:about |only |another )?(?:[\\p{Sc}]?\\s*\\d|" +
                "(?:one|two|three|four|five|six|seven|eight|nine|ten|twenty|fifty|a hundred)\\b))", RegexOption.IGNORE_CASE,
        )
        private val alleyShortcut = Regex("\\bcut through (?=(?:the|that|this) (?:back alley|alley|parking lot|park|woods)\\b)",
            RegexOption.IGNORE_CASE)
        private val routeTurn = Regex("\\bturn around(?= before (?:you |we )?(?:cross|reach|get to)\\b)", RegexOption.IGNORE_CASE)
        private val beingWatched = Regex("\\bthey(?:'ve got| have(?: got)?| got) eyes on us\\b", RegexOption.IGNORE_CASE)
        private val securityGuard = Regex("\\b(the|a|that) guard\\b", RegexOption.IGNORE_CASE)
        private val questionStart = Regex(
            "^(?:(?:do|does|did|can|could|would|will|should|is|are|were)\\s+(?:i|it|you|he|she|they|we|there|the|this|that)\\b|" +
                "(?:what|where|who|which|why|when|how)\\s+)", RegexOption.IGNORE_CASE,
        )
    }
}
