// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import com.k2fsa.sherpa.onnx.AudioEvent
import com.k2fsa.sherpa.onnx.AudioTagging
import com.k2fsa.sherpa.onnx.AudioTaggingConfig
import com.k2fsa.sherpa.onnx.AudioTaggingModelConfig

internal class LiveMusicGate(private val context: Context) : AutoCloseable {
    private var model: AudioTagging? = null
    private var unavailable = false

    fun isLikelySong(samples: FloatArray): Boolean {
        if (unavailable || samples.size < LIVE_SAMPLE_RATE * 6 / 5) return false
        return runCatching {
            val tagging = model ?: AudioTagging(context.assets, AudioTaggingConfig(
                model = AudioTaggingModelConfig(ced = "live-audio/ced-tiny-int8.onnx"),
                labels = "live-audio/ced-labels.csv",
                topK = 14,
            )).also { model = it }
            val stream = tagging.createStream()
            try {
                stream.acceptWaveform(samples, LIVE_SAMPLE_RATE)
                musicOnly(tagging.compute(stream, 14))
            } finally {
                stream.release()
            }
        }.getOrElse {
            unavailable = true
            close()
            false
        }
    }

    private fun musicOnly(events: Array<AudioEvent>): Boolean {
        val scores = events.associate { it.name to it.prob }
        fun best(vararg tags: String) = tags.maxOf { scores[it] ?: 0f }
        val music = best("Music", "Background music", "Song")
        val singing = best("Singing", "Song", "Choir", "Chant", "Rapping")
        val voice = best("Speech", "Conversation", "Narration, monologue", "Male speech, man speaking",
            "Female speech, woman speaking")
        return music >= .55f && singing >= .47f && maxOf(voice * 2f, .35f) < singing
    }

    override fun close() {
        model?.release()
        model = null
    }
}
