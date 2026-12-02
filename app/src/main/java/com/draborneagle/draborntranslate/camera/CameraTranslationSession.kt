// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import com.draborneagle.draborntranslate.TranslationInput
import com.draborneagle.draborntranslate.TranslationReply
import com.gametranslator.gametranslator_mobile.core.StabilizerKind
import com.gametranslator.gametranslator_mobile.core.SubtitleStabilizer

internal data class CameraTranslation(val text: CameraText, val turkish: String, val fromPack: Boolean)

internal data class CameraOutput(
    val showing: List<CameraTranslation> = emptyList(),
    val waiting: Boolean = false,
    val failed: Boolean = false,
)

/** Main-thread state. While the translator is busy, only the newest stable targets are kept. */
internal class CameraTranslationSession(
    private val clock: () -> Long,
    private val translate: (TranslationInput, () -> Boolean, (TranslationReply) -> Unit) -> Unit,
    private val render: (CameraOutput) -> Unit,
) {
    private data class Target(val text: CameraText, val previous: String? = null)
    private data class CacheKey(val mode: CameraMode, val text: String, val previous: String?)

    private val captions = SubtitleStabilizer(clock = clock, acceptCompletedSentence = false, minTextLength = 2)
    private val cache = object : LinkedHashMap<CacheKey, TranslationReply>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, TranslationReply>?) = size > 96
    }
    private val failed = mutableMapOf<CacheKey, Long>()
    private var mode = CameraMode.SUBTITLES
    private var targets = emptyList<Target>()
    private var screenKeys = emptySet<String>()
    private var latestSubtitle: Target? = null
    private var lastSubtitleSeen = 0L
    private var blankSince: Long? = null
    private var busy = false
    @Volatile private var visible = emptySet<CacheKey>()
    @Volatile private var generation = 0L

    fun refreshPack() = cache.clear()

    fun reset(nextMode: CameraMode) {
        generation++
        visible = emptySet()
        mode = nextMode
        targets = emptyList()
        screenKeys = emptySet()
        latestSubtitle = null
        lastSubtitleSeen = 0L
        blankSince = null
        failed.clear()
        captions.reset()
        render(CameraOutput())
    }

    fun read(readings: List<CameraText>) {
        targets = if (mode == CameraMode.SUBTITLES) subtitle(readings.firstOrNull()) else screen(readings)
        visible = targets.mapTo(mutableSetOf(), ::key)
        failed.keys.retainAll(visible)
        update()
    }

    private fun subtitle(text: CameraText?): List<Target> {
        val now = clock()
        if (text == null) {
            val since = blankSince ?: now.also { blankSince = it }
            if (now - since < 620L) return targets
            captions.reset()
            return emptyList()
        }
        blankSince = null
        if (text.key == latestSubtitle?.text?.key) lastSubtitleSeen = now
        val action = captions.feed(text.source)
        when (action.kind) {
            StabilizerKind.NONE -> return targets
            StabilizerKind.CLEAR -> return emptyList()
            StabilizerKind.TRANSLATE, StabilizerKind.RESTORE -> {
                if (action.text == null) return targets
                val cue = CameraText(action.text, text.box)
                val prior = latestSubtitle
                val previous = when {
                    prior?.text?.key == cue.key -> prior.previous
                    now - lastSubtitleSeen in 0L..6500L -> prior?.text?.source
                    else -> null
                }
                val target = Target(cue, previous)
                latestSubtitle = target
                lastSubtitleSeen = now
                return listOf(target)
            }
        }
    }

    private fun screen(readings: List<CameraText>): List<Target> {
        val confirmed = readings.filter { it.key in screenKeys }.map { Target(it) }
        screenKeys = readings.mapTo(mutableSetOf(), CameraText::key)
        return confirmed
    }

    private fun key(target: Target) = CacheKey(mode, target.text.key, target.previous?.let(::cameraTextKey))

    private fun update() {
        val showing = targets.mapNotNull { target ->
            val reply = cache[key(target)] ?: return@mapNotNull null
            reply.text?.let { CameraTranslation(target.text, it, reply.fromPack) }
        }
        val pending = targets.firstOrNull { target -> key(target) !in cache && (failed[key(target)] ?: 0L) <= clock() }
        render(CameraOutput(showing, pending != null || busy && showing.isEmpty() && targets.isNotEmpty(),
            showing.isEmpty() && targets.isNotEmpty() && pending == null && !busy))
        if (busy || pending == null) return

        val request = key(pending)
        val requestGeneration = generation
        val current = { requestGeneration == generation && request in visible }
        busy = true
        translate(TranslationInput(pending.text.source, mode.area, pending.previous), current) { reply ->
            busy = false
            if (current()) {
                if (!reply.text.isNullOrBlank()) cache[request] = reply
                else failed[request] = clock() + 1300L
            }
            update()
        }
    }
}
