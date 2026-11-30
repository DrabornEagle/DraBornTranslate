// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import com.k2fsa.sherpa.onnx.OnlinePunctuation
import com.k2fsa.sherpa.onnx.OnlinePunctuationConfig
import com.k2fsa.sherpa.onnx.OnlinePunctuationModelConfig

internal class DialoguePunctuation(private val context: Context) : AutoCloseable {
    private var model: OnlinePunctuation? = null
    private var unavailable = false

    fun restore(text: String): String {
        if (unavailable) return text
        return try {
            val worker = model ?: open().also { model = it }
            worker.addPunctuation(text)
        } catch (_: Exception) {
            unavailable = true
            text
        } catch (_: LinkageError) {
            unavailable = true
            text
        }
    }

    private fun open(): OnlinePunctuation {
        val weights = "live-audio/dialogue-punct.int8.onnx"
        val vocab = "live-audio/dialogue-punct.vocab"
        context.assets.open(weights).close()
        context.assets.open(vocab).close()
        return OnlinePunctuation(context.assets, OnlinePunctuationConfig(
            model = OnlinePunctuationModelConfig(cnnBilstm = weights, bpeVocab = vocab),
        ))
    }

    override fun close() {
        model?.release()
        model = null
    }
}
