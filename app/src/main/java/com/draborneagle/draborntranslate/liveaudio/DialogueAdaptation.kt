// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

/** Resolves an idiom only where the surrounding words support its conversational sense. */
internal object DialogueAdaptation {
    private val case = RegexOption.IGNORE_CASE
    private val policeRewrites = listOf(
        Regex("""\b(?:till|until) the heat dies down\b""", case) to "until the police stop looking for us",
        Regex("""\b(?:the|this) spot(?:'s| is) hot\b""", case) to "the police are watching this place",
    )
    private val casual = listOf(
        Regex("""\blay low\b""", case) to "stay out of sight",
        Regex("""\bratting (him|her|them|you) out\b""", case) to "reporting $1 to the police",
        Regex("""\b(?:rat|snitch) on (him|her|them|you|us)\b""", case) to "report $1 to the police",
        Regex("""\b(he|she|you|they) had my back\b""", case) to "$1 protected me",
        Regex("""\b(?:i have got|i have|i got) a line on some work\b""", case) to "I heard about a job we might get",
        Regex("""\b(?:he|she|they) (?:has|have|got) us in (?:his|her|their) sights\b""", case) to "$1 is aiming at us",
        Regex("""\b(you|we|they) pulled through\b""", case) to "$1 got it done",
        Regex("""\byou were (?:gonna|going to) bail(?=[.!?,]|$)""", case) to "you were going to leave me behind",
        Regex("""\bget your ass in the car\b""", case) to "get in that damn car",
        Regex("""\bget the hell out of here(?=,? (?:i knew|no way|you'?re kidding))""", case) to "you've got to be kidding",
        Regex("""\bthere(?:'s| is) no way i'm (?:going|coming) back\b""", case) to "I will never go back",
        Regex("""\bafter sundown\b""", case) to "after the sun goes down",
        Regex("""\bnow (?:we have|we've got|we got) (.{3,60}?) on our tail\b""", case) to "now $1 is chasing us",
    )
    private val firearms = Regex("""\b(?:gun|pistol|rifle|shooting|armed|bullets|silah)\b""")
    private val strapped = Regex("""\b(he's|she's|that guy is) strapped(?=[.!?,]|$)""", case)

    fun clarify(source: String, environment: String, police: Boolean): String {
        val armed = if (firearms.containsMatchIn(environment)) strapped.replace(source, "$1 carrying a gun") else source
        val lines = if (police) policeRewrites + casual else casual
        return lines.fold(armed) { text, (pattern, replacement) ->
            pattern.replace(text) { match ->
                var result = replacement
                for (index in 1 until match.groupValues.size) result = result.replace("\$$index", match.groupValues[index])
                result.replaceFirstChar { if (match.value.first().isUpperCase()) it.uppercaseChar() else it }
            }
        }
    }
}
