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

internal class ContextTranslation(
    mode: LiveMode,
    private val punctuate: (String) -> String = { it },
    private val contextual: ((String, String?) -> String?)? = null,
    inference: (String, Int) -> String?,
) {
    private val width = when (mode) {
        LiveMode.FAST -> 2
        LiveMode.BALANCED -> 3
        LiveMode.QUALITY -> 4
    }
    private val pipeline = GameTranslationPipeline(packLookup = { null }) { inference(it, width) }
    private data class Line(val english: String, val endMs: Long)
    private data class Key(val previous: String?, val input: String)
    var activeEngine = ""
        private set
    private val prior = ArrayDeque<Line>()
    private val cache = object : LinkedHashMap<Key, String>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, String>?): Boolean = size > 128
    }

    private val contextualCache = object : LinkedHashMap<Key, String>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, String>?): Boolean = size > 128
    }

    fun remember(english: String, endMs: Long) {
        if (prior.size == 3) prior.removeFirst()
        prior.addLast(Line(english, endMs))
    }

    fun translate(english: String, scene: String?, startMs: Long): String? {
        val text = LiveLanguage.matchingKey(english)
        val recent = prior.filter { startMs - it.endMs in -220L..8500L }
        val environment = LiveLanguage.key((listOfNotNull(scene) + recent.map(Line::english) + english).joinToString(" "))
        val weather = weatherTerms.containsMatchIn(environment) && !policeTerms.containsMatchIn(LiveLanguage.key(english))
        val police = !weather && policeTerms.containsMatchIn(environment)
        val literalForest = forestTerms.containsMatchIn(environment)
        val previousLine = recent.lastOrNull()?.english
        val topical = contextualPhrases(text, police, literalForest, environment, previousLine)
        activeEngine = "Diyalog sözlüğü"
        if (topical != null) return topical
        if (LiveLanguage.properNames.any { LiveLanguage.key(it) == text }) return english
        val original = restorePunctuation(english)
        val clarified = DialogueAdaptation.clarify(original, environment, police)
        val meaning = LiveMeaning(english)
        val input = spokenPunctuation(rewriteDialogue(clarified, environment, police))
        val previous = previousLine?.takeIf { DialogueContext.mightNeedPrevious(input) }
            ?.let(::restorePunctuation)?.let(::spokenPunctuation)
        val key = Key(previous, input)
        activeEngine = "Töz-Çevir-1"
        val direct = cache[key] ?: pipeline.translate(TranslationInput(input, previousSubtitle = previous)).text
            ?.trim()?.takeIf(meaning::accepts)?.let(::capitalizeSentences)?.also { cache[key] = it }
        if (direct != null || contextual == null) return direct

        val prepared = spokenPunctuation(clarified)
        val background = if (clarified == original) DialoguePrompt.background(original, recent.map(Line::english)) else null
        val fallbackKey = Key(background, prepared)
        val candidate = contextualCache[fallbackKey] ?: contextual.invoke(prepared, background)
            ?.trim()?.takeIf(meaning::accepts)?.let(::capitalizeSentences)
        if (candidate != null) {
            contextualCache[fallbackKey] = candidate
            activeEngine = "Hy-MT2"
        }
        return candidate
    }

    private fun restorePunctuation(text: String): String {
        val proposed = punctuate(text).trim()
        // The punctuation model can adjust case and pauses. The recognized words are authoritative.
        return if (LiveLanguage.key(proposed) == LiveLanguage.key(text)) LiveLanguage.clean(proposed) ?: text else text
    }

    private fun spokenPunctuation(text: String): String {
        val line = text.trimEnd(',', ';', ':', ' ')
        if (emphaticRefusal.containsMatchIn(line)) return line.trimEnd('?', '.', '!') + "!"
        if (DialogueEvidence.startsCondition(line) && ',' in line) return line.trimEnd('?', '.', '!') + "."
        if (line.lastOrNull() in listOf('.', '?', '!')) return line
        return line + if (questionStart.containsMatchIn(line)) "?" else "."
    }

    private fun rewriteDialogue(text: String, environment: String, police: Boolean): String {
        val plain = (if (police) text.replace(policeSlang, "the police") else text)
            .replace(chargedAnAmount, "made $1 pay ")
            .replace(alleyShortcut, "go through ")
            .replace(routeTurn, "turn back")
            .replace(beingWatched, "they are watching us")
            .replace(paymentContrast, "$1, not $2")
            .replace(amountInBucks, "$1 dollars")
            .replace(twoDirections, "$1. $2")
            .replace(commandAfterStatement, "$1. ")
            .replace(checkQuestion, "Are you sure ")
            .replace(thinkQuestion, "Do you think ")
            .replace(holdupQuestion, "What is taking so long?")
            .replace(beforeDark, "before it gets dark")
            .replace(engineFailure, "$1 does not start")
            .replace(nextTo, "$1 next to the ")
            .replace(takeTheRap, "$1 the blame")
            .replace(tryingToPlay, "trying to trick $1")
            .replace(leaveMeAlone) { if (it.groupValues[1].equals("my", true)) "stop bothering me" else "stop bothering us" }
            .replace(layLow, "stay out of sight")
            .replace(sunrise, "the sun is rising")
            .replace(dealWithdrawal, "$1 backed out of the deal")
            .replace(outsideBack, " $1 behind the building")
            .replace(warrant, "an arrest warrant for $1")
            .replace(saidEllipsis, "$1. $3 $2")
        val chase = if (police) plain.replace(lostTail, "got away from the person following us") else plain
        val words = if (prisonTerms.containsMatchIn(environment)) chase else chase.replace(securityGuard, "$1 security guard")
        val question = (checkQuestion.containsMatchIn(text) || thinkQuestion.containsMatchIn(text)) &&
            words.dropLast(1).none { it in ".?!" }
        val corrected = if (question) words.trimEnd('.', '?', '!') + "?" else words
        return corrected.replaceFirstChar { if (text.first().isUpperCase()) it.uppercaseChar() else it }
    }

    private fun capitalizeSentences(text: String): String {
        val capitalized = text.replaceFirstChar { it.titlecase(turkish) }
        return sentenceInitial.replace(capitalized) { match ->
            match.groupValues[1] + match.groupValues[2].uppercase(turkish)
        }
    }

    private fun contextualPhrases(
        normal: String, police: Boolean, literalForest: Boolean, environment: String, previous: String?,
    ): String? = when (normal) {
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
        "get down" -> when {
            shots.containsMatchIn(environment) -> "Yere yat!"
            elevation.containsMatchIn(environment) -> "Aşağı in."
            else -> "Eğil!"
        }
        "back off" -> "Geri çekil!"
        "floor it" -> "Gaza bas!"
        "my bad" -> "Benim hatam."
        "i got to go", "i gotta go" -> "Gitmem lazım."
        "no way" -> "Yok artık!"
        "do not bullshit me", "don t bullshit me" -> "Bana palavra sıkma."
        "do not get cute with me", "don t get cute with me" -> "Bana numara yapma."
        "i am good" -> if (previous?.let { offer.containsMatchIn(it) } == true) "Sağ ol, gerek yok." else null
        "he s clean", "she s clean" -> if (drugScreen.containsMatchIn(environment)) "Testi temiz çıktı." else null
        "we got heat on us", "we have heat on us" -> when {
            police -> "Polis peşimize düştü."
            weatherTerms.containsMatchIn(environment) -> "Sıcak bastırdı."
            else -> "Peşimizdeler."
        }
        "lay low till the heat dies down", "lay low until the heat dies down" ->
            if (police) "Polis peşimizi bırakana kadar ortalıkta görünme." else null
        "you are killing me man", "you are killing me" ->
            if (expenseTerms.containsMatchIn(environment)) "Yuh, bu kadar da olmaz." else null
        "this ain t worth the trouble", "this ai not worth the trouble", "this is not worth the trouble" ->
            "Bunun için başımızı belaya sokmaya değmez."
        "we are not out of the woods yet" -> if (literalForest) null else "Henüz tehlikeyi atlatmadık."
        "you set me up" -> "Bana tuzak kurdun."
        "the coast is clear" -> if (police) "Ortalık temiz." else null
        else -> null
    }

    companion object {
        private val policeTerms = Regex("\\b(police|cops|cop|sheriff|sirens|polis|chase)\\b")
        private val weatherTerms = Regex("""\b(?:weather|degrees|shade|heatwave|temperature|humidity|ac (?:is|just|died)|air conditioning|sicaklik)\b""")
        private val expenseTerms = Regex("""\b(?:bucks|dollars|charged|price|expensive|overpriced|costs)\b""")
        private val forestTerms = Regex("\\b(forest|woodland|trees|trail|orman|agac)\\b")
        private val prisonTerms = Regex("\\b(prison|jail|inmate|warden|cezaevi|hapishane|mahkum)\\b")
        private val turkish = Locale.forLanguageTag("tr-TR")
        private val sentenceInitial = Regex("""([.!?]\s+)(\p{Ll})""")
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
        private val paymentContrast = Regex("""(\b\d+\s+(?:bucks|dollars|euros|pounds)) not (\d+\b)""", RegexOption.IGNORE_CASE)
        private val amountInBucks = Regex(
            """\b(\d+|(?:one|two|five|ten|twenty|fifty|hundred|thousand)) bucks\b""", RegexOption.IGNORE_CASE,
        )
        private val twoDirections = Regex(
            """(\b(?:turn|go) (?:right|left) (?:if|when|until) [^.!?,]{4,75}?),?\s+((?:go|turn) (?:left|right)\b)""",
            RegexOption.IGNORE_CASE,
        )
        private val checkQuestion = Regex("^you sure[,]?\\s+", RegexOption.IGNORE_CASE)
        private val thinkQuestion = Regex(
            """^you think[,]?\s+(?=(?:i|he|she|we|they|it|there) (?:can|could|should|will|would)\b)""", RegexOption.IGNORE_CASE,
        )
        private val holdupQuestion = Regex("""^what(?:'s| is) the hold[- ]?up[.!?,]?(?=\s|$)""", RegexOption.IGNORE_CASE)
        private val beforeDark = Regex("""\bbefore dark\b""", RegexOption.IGNORE_CASE)
        private val engineFailure = Regex("""\b((?:the|my|your|our) (?:engine|car|truck|bike)) won't start\b""", RegexOption.IGNORE_CASE)
        private val nextTo = Regex(
            """\b(wait|stand|stop|meet|park) by the (?=(?:bridge|gate|door|fence|wall|road|store|truck|car)\b)""", RegexOption.IGNORE_CASE,
        )
        private val commandAfterStatement = Regex(
            """(\b(?:i'm|he's|she's|they're|we're|it's|there's|i am|he is|she is|they are|we are)[^.!?,]{6,90}),\s*(?=(?:keep an eye on|keep your eyes on|watch|check|be careful)\b)""",
            RegexOption.IGNORE_CASE,
        )
        private val takeTheRap = Regex("""\b(take|takes|taking|took|taken) the rap\b""", RegexOption.IGNORE_CASE)
        private val tryingToPlay = Regex("""\btrying to play (me|you|us|them|him|her)\b(?! (?:a|the|some) )""", RegexOption.IGNORE_CASE)
        private val leaveMeAlone = Regex("""\bget off (my|our) back\b""", RegexOption.IGNORE_CASE)
        private val layLow = Regex("""\bkeep your head down(?= for (?:a couple of|a few|several|two|three) days\b)""", RegexOption.IGNORE_CASE)
        private val sunrise = Regex("""\bthe sun is coming up\b""", RegexOption.IGNORE_CASE)
        private val dealWithdrawal = Regex("""\b(the buyer|the seller|the investor) pulled out\b(?! of )""", RegexOption.IGNORE_CASE)
        private val outsideBack = Regex("""\s(be|wait|meet) out back\b""", RegexOption.IGNORE_CASE)
        private val warrant = Regex("""\ba warrant out for (him|her|them|you)\b""", RegexOption.IGNORE_CASE)
        private val saidEllipsis = Regex(
            """(\b(?:was|were|is|are) (down|offline|closed|open|late|dirty|broken))\.\s*((?:he|she|they) said [^.!?]{2,70}\b(?:was|were|is|are))(?=[.!?]?$)""",
            RegexOption.IGNORE_CASE,
        )
        private val lostTail = Regex("""\blost (?:the|our) tail\b""", RegexOption.IGNORE_CASE)
        private val shots = Regex("""\b(?:shooting|gunfire|shots|firing|bullets|ates|mermi)\b""")
        private val elevation = Regex("""\b(?:ladder|stairs|roof|upstairs|balcony|scaffold|merdiven|cati)\b""")
        private val drugScreen = Regex("""\b(?:drug test|tested (?:him|her) for drugs|drug screening)\b""")
        private val offer = Regex("""^(?:would you like|do you want|want (?:some|another|a|me to))\b""", RegexOption.IGNORE_CASE)
        private val emphaticRefusal = Regex("""^(?:no chance in hell|no way in hell)\b""", RegexOption.IGNORE_CASE)
        private val questionStart = Regex(
            "^(?:(?:do|does|did|can|could|would|will|should|is|are|were)\\s+(?:i|it|you|he|she|they|we|there|the|this|that)\\b|" +
                "(?:what|where|who|which|why|when|how)(?:'(?:d|s|re|ve|ll)|\\s+(?:do|does|did|is|are|was|were|can|could|will|would))\\s+|" +
                "(?:who|what happened|what went wrong|want another)\\b)", RegexOption.IGNORE_CASE,
        )
    }
}
