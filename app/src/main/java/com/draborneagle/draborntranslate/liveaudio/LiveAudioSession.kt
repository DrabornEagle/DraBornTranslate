// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import com.draborneagle.draborntranslate.GameReadingProfile
import com.draborneagle.draborntranslate.TranslationInput
import com.draborneagle.draborntranslate.TranslationReply
import com.draborneagle.draborntranslate.camera.CameraSceneIdentity

internal enum class AudioEngine(val title: String, val profile: GameReadingProfile) {
    TOZ("Normal Çeviri", GameReadingProfile.GENERAL),
    GTA("GTA 6-Özel Çeviri", GameReadingProfile.GTA_6);

    companion object {
        private fun settings(context: Context) = context.getSharedPreferences("live_voice", Context.MODE_PRIVATE)
        fun selected(context: Context) = entries.firstOrNull { it.name == settings(context).getString("engine", null) } ?: TOZ
        fun select(context: Context, engine: AudioEngine) = settings(context).edit().putString("engine", engine.name).apply()
    }
}

internal enum class AudioStage { READY, PREPARING, LISTENING, INTERRUPTED, PAUSED, ERROR }

internal data class AudioSubtitle(val turkish: String, val english: String, val latencyMs: Long, val fromArchive: Boolean)

internal data class AudioState(
    val stage: AudioStage = AudioStage.READY,
    val meter: SpeechMeter = SpeechMeter(-90f, false, false),
    val mission: CameraSceneIdentity? = null,
    val missionArchiveUnavailable: Boolean = false,
    val subtitle: AudioSubtitle? = null,
    val pending: String? = null,
    val failed: String? = null,
    val issue: String? = null,
) {
    val active get() = stage in setOf(AudioStage.PREPARING, AudioStage.LISTENING, AudioStage.INTERRUPTED)
}

/** State and observers belong to the main thread. The service owns the work across rotations. */
internal object LiveAudioSession {
    private val observers = linkedSetOf<(AudioState) -> Unit>()
    var state = AudioState()
        private set

    fun update(change: (AudioState) -> AudioState) {
        val next = change(state)
        if (next == state) return
        state = next
        observers.toList().forEach { it(next) }
    }

    fun observe(observer: (AudioState) -> Unit) {
        observers.add(observer)
        observer(state)
    }

    fun remove(observer: (AudioState) -> Unit) { observers.remove(observer) }
}

internal data class AudioTranslationUpdate(
    val mission: CameraSceneIdentity?,
    val subtitle: AudioSubtitle? = null,
    val pending: String? = null,
    val failed: String? = null,
)

/** An archive hit goes straight to the screen. While a line translates, only the latest line waits. */
internal class AudioTranslationSession(
    private val now: () -> Long,
    private val translate: (TranslationInput, () -> Boolean, (TranslationReply) -> Unit) -> Unit,
    private val render: (AudioTranslationUpdate) -> Unit,
) {
    private data class Cue(val phrase: SpokenLine, val previousSubtitle: String?)

    var missions: MissionSpeech? = null
    private var last: SpokenLine? = null
    private var translating = false
    private var skippedLast = false
    @Volatile private var waiting: Cue? = null
    @Volatile private var request = 0L

    fun heard(phrase: SpokenLine) {
        val previous = last
        if (previous != null && phrase.endMs <= previous.endMs) return
        last = phrase
        val archived = missions?.observe(phrase.english, phrase.endMs)?.turkish
        if (archived != null) {
            cancelPending()
            display(phrase, archived, fromArchive = true)
            return
        }

        val prior = previous?.takeIf { phrase.startMs - it.endMs in 0..CONTEXT_MS }?.english
        val cue = Cue(phrase, prior)
        if (translating) waiting = cue else submit(cue)
    }

    private fun submit(cue: Cue) {
        val token = ++request
        val phrase = cue.phrase
        val canSkip = !skippedLast
        fun superseded() = canSkip && waiting != null && now() - phrase.endMs >= CATCH_UP_MS
        translating = true
        render(AudioTranslationUpdate(missions?.active(now()), pending = phrase.english))
        translate(TranslationInput(phrase.english, previousSubtitle = cue.previousSubtitle),
            { request == token && !superseded() }) { result ->
            if (request != token) return@translate
            translating = false
            val next = waiting
            skippedLast = superseded()
            waiting = null
            if (!skippedLast) {
                if (!result.text.isNullOrBlank()) display(phrase, result.text, fromArchive = result.fromPack)
                else if (next == null) render(AudioTranslationUpdate(missions?.active(now()), failed = phrase.english))
            }
            next?.let(::submit)
        }
    }

    private fun display(phrase: SpokenLine, turkish: String, fromArchive: Boolean) {
        val subtitle = AudioSubtitle(turkish, phrase.english, (now() - phrase.endMs).coerceAtLeast(0), fromArchive)
        render(AudioTranslationUpdate(missions?.active(now()), subtitle = subtitle))
    }

    private fun cancelPending() {
        request++
        waiting = null
        translating = false
        skippedLast = false
    }

    fun reset() {
        cancelPending()
        last = null
    }

    private companion object {
        const val CONTEXT_MS = 6_500L
        const val CATCH_UP_MS = 1_800L
    }
}
