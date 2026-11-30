// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import java.util.Locale

internal object DialogueEvidence {
    private val looseConsonant = Regex("^[b-hj-np-z]\\s+(?!(?:team|grade|class|side|squad|section)\\b)", RegexOption.IGNORE_CASE)
    private val unfinishedTail = Regex("\\b(?:the|a|an|my|your|our|their|each|every|and|or|but|because|although|unless|even if|so that)$")
    private val initialCondition = Regex("^(?:if|unless|when|as soon as|even if)\\s", RegexOption.IGNORE_CASE)
    private val hesitation = LiveLanguage.tokenKeys("uh um erm uhm").toSet()

    fun brokenStart(text: String?, firstToken: String?): Boolean =
        text != null && firstToken?.firstOrNull()?.isWhitespace() == false && looseConsonant.containsMatchIn(text)

    fun needsEnding(text: String): Boolean {
        val tail = text.trimEnd()
        if (tail.endsWith('?') || tail.endsWith('!')) return false
        return unfinishedTail.containsMatchIn(tail.trimEnd('.', ',', '…').lowercase(Locale.US))
    }

    fun startsCondition(text: String): Boolean = initialCondition.containsMatchIn(text)

    fun sameArchiveWords(heard: IntArray, archived: IntArray): Boolean {
        val incoming = heard.filterNot(hesitation::contains)
        if (incoming.size < 5) return false
        return incoming == archived.filterNot(hesitation::contains)
    }

    fun trimOverlap(previous: String, next: String): String {
        val before = previous.split(' ')
        val after = next.split(' ')
        val repeated = (minOf(5, after.size, before.size) downTo 2).firstOrNull { length ->
            LiveLanguage.key(before.takeLast(length).joinToString(" ")) == LiveLanguage.key(after.take(length).joinToString(" "))
        } ?: 0
        return after.drop(repeated).joinToString(" ")
    }
}

internal class SpokenUtterances {
    private data class Piece(val text: String, val start: Long, val end: Long, val cut: Boolean)
    data class Complete(val text: String, val startMs: Long, val joined: Boolean)

    private var held: Piece? = null
    private var rejected = 0

    fun accept(
        text: String, startMs: Long, endMs: Long, overlaps: Boolean, cut: Boolean, finalEndpoint: Boolean = false,
    ): Complete? {
        val prior = held?.takeIf { startMs - it.end in -250L..580L && (!it.cut || overlaps) }
        if (held != null && prior == null) rejected++
        held = null
        val joined = if (prior == null) text else {
            val remainder = if (overlaps) DialogueEvidence.trimOverlap(prior.text, text) else text
            (prior.text.trimEnd('.', '…', ',') + " " + remainder).trimEnd()
        }
        val start = prior?.start ?: startMs
        if (!finalEndpoint && (DialogueEvidence.needsEnding(joined) || cut && DialogueEvidence.startsCondition(joined))) {
            if (endMs - start <= 6600L) held = Piece(joined, start, endMs, cut) else rejected++
            return null
        }
        return Complete(joined, start, prior != null)
    }

    fun expire(nowMs: Long, speaking: Boolean) {
        if (held?.let { nowMs - it.end > if (speaking) 6600L else 1750L } == true) {
            held = null
            rejected++
        }
    }

    fun takeRejected(): Int = rejected.also { rejected = 0 }
}
