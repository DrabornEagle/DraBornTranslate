// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.draborneagle.draborntranslate.WhisperClipNative
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** The bundled clip recognizer checks suspect phrases off the microphone thread. */
internal class LiveSpeechVerifier(private val context: Context) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()
    @Volatile private var closed = false
    private var handle = 0L
    private var unavailable = false

    @Synchronized
    fun verify(phrase: SpeechReview, current: () -> Boolean, deliver: (SpokenLine) -> Unit) {
        if (closed || !busy.compareAndSet(false, true)) return
        worker.execute {
            fun wanted() = !closed && current() &&
                SystemClock.elapsedRealtime() - phrase.line.endMs <= MAX_REVIEW_AGE_MS
            try {
                if (unavailable || !wanted()) return@execute
                val model = openModel()
                if (model == 0L || !wanted()) return@execute
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 3)
                val result = WhisperClipNative.read(model, phrase.audio, threads) ?: return@execute
                val text = result.toString(Charsets.UTF_8).lineSequence()
                    .map { it.substringAfterLast('\t', "").trim() }
                    .filter(String::isNotEmpty)
                    .joinToString(" ")
                val accepted = LiveLanguage.corroboratedSpeech(phrase.line.english, text) ?: return@execute
                if (wanted()) deliver(phrase.line.copy(english = PortalSpeechRecognizer.punctuate(accepted)))
            } catch (error: LinkageError) {
                unavailable = true
                Log.w("LiveAudio", "İkinci ses tanıma motoru bu cihazda kullanılamıyor", error)
            } catch (error: Exception) {
                Log.w("LiveAudio", "Konuşma doğrulanamadı", error)
            } finally {
                busy.set(false)
            }
        }
    }

    private fun openModel(): Long {
        if (handle != 0L) return handle
        val opened = WhisperClipNative.open(context.assets)
        if (opened == 0L) unavailable = true
        return synchronized(this) {
            handle = opened
            opened
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (handle != 0L) WhisperClipNative.stop(handle)
        worker.execute { if (handle != 0L) WhisperClipNative.close(handle) }
        worker.shutdown()
    }

    private companion object {
        const val MAX_REVIEW_AGE_MS = 2_250L
    }
}
