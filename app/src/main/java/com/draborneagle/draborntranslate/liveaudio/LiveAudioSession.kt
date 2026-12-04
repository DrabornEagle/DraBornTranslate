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

/** An archive hit goes straight to the screen. Stale inference cannot overwrite a newer cue. */
internal class AudioTranslationSession(
    private val now: () -> Long,
    private val translate: (TranslationInput, () -> Boolean, (TranslationReply) -> Unit) -> Unit,
    private val render: (AudioTranslationUpdate) -> Unit,
) {
    var missions: MissionSpeech? = null
    private var last: SpokenLine? = null
    @Volatile private var request = 0L

    fun heard(phrase: SpokenLine) {
        val previous = last
        if (previous != null && phrase.endMs <= previous.endMs) return
        if (now() - phrase.endMs > MAX_LATENCY_MS) return
        last = phrase
        val token = ++request
        val deadline = phrase.endMs + MAX_LATENCY_MS
        val archived = missions?.observe(phrase.english, phrase.endMs)
        fun mission() = missions?.active(now())
        fun display(turkish: String, fromArchive: Boolean) {
            val subtitle = AudioSubtitle(turkish, phrase.english, (now() - phrase.endMs).coerceAtLeast(0), fromArchive)
            render(AudioTranslationUpdate(mission(), subtitle = subtitle))
        }
        archived?.turkish?.let {
            display(it, true)
            return
        }

        render(AudioTranslationUpdate(mission(), pending = phrase.english))
        val prior = previous?.takeIf { phrase.startMs - it.endMs in 0..CONTEXT_MS }?.english
        translate(TranslationInput(phrase.english, previousSubtitle = prior),
            { request == token && now() <= deadline }) { result ->
            if (request == token) {
                if (now() <= deadline && !result.text.isNullOrBlank()) display(result.text, false)
                else render(AudioTranslationUpdate(mission(), failed = phrase.english))
            }
        }
    }

    fun reset() {
        request++
        last = null
    }

    private companion object {
        const val MAX_LATENCY_MS = 4_500L
        const val CONTEXT_MS = 7_500L
    }
}
