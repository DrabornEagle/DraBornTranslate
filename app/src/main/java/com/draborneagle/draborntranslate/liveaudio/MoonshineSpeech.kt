// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal interface LiveSpeech : AutoCloseable {
    fun push(frame: MicFrame, thermal: Int): SpeechProgress
}

internal class MoonshineDecoder(context: Context, model: SpeechModel) : AutoCloseable {
    private fun path(model: SpeechModel, context: Context, name: String) = model.assetDirectory?.let {
        "$it/$name"
    } ?: File(LiveModels.directory(context, model), name).absolutePath

    private val recognizer = OfflineRecognizer(
        assetManager = context.assets.takeIf { model.assetDirectory != null },
        config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
            moonshine = OfflineMoonshineModelConfig(
                encoder = path(model, context, "encoder_model.ort"),
                mergedDecoder = path(model, context, "decoder_model_merged.ort"),
            ),
            tokens = path(model, context, "tokens.txt"),
            numThreads = if (Runtime.getRuntime().availableProcessors() >= 6) 2 else 1,
        )),
    )

    fun read(audio: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(audio, LIVE_SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    override fun close() { recognizer.release() }
}

internal class MoonshineSpeech(
    context: Context,
    model: SpeechModel,
    options: LiveOptions,
    private val output: (SpeechPhrase) -> Unit,
    private val skipped: () -> Unit,
    private val rejected: () -> Unit,
    private val failure: (String) -> Unit,
) : LiveSpeech {
    private val closed = AtomicBoolean()
    private val pending = ArrayBlockingQueue<VoiceSegment>(3)
    private val vad = openVoiceDetector(context)
    private val audio = DialogueAudio(options.noise, options.microphone)
    private val segments = VoiceSegments(options.mode, ::enqueue)
    private var lastEpoch = Long.MIN_VALUE
    private var lastSequence = Long.MIN_VALUE
    @Volatile private var lastText = ""
    @Volatile private var firstTextMs: Long? = null

    private val decode = Thread({
        try {
            MoonshineDecoder(context, model).use { decoder ->
                while (!closed.get()) {
                    val segment = pending.poll(160, TimeUnit.MILLISECONDS) ?: continue
                    val now = SystemClock.elapsedRealtime()
                    if (now - segment.endMs > 4100 && pending.isNotEmpty()) {
                        skipped()
                        continue
                    }
                    val text = LiveLanguage.clean(decoder.read(DialogueAudio.levelSegment(segment)))
                    if (closed.get()) break
                    if (text == null) {
                        rejected()
                        continue
                    }
                    lastText = text
                    firstTextMs = (SystemClock.elapsedRealtime() - segment.startMs).coerceAtLeast(0)
                    output(SpeechPhrase(text, null, FloatArray(0), segment.startMs, segment.endMs, segment.strongFrames,
                        segment.voicedFrames, segment.peak, segment.continuation, cutOff = segment.cutOff,
                        direct = true))
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!closed.get()) failure(error.localizedMessage ?: "Moonshine konuşma modeli açılamadı.")
        } catch (_: LinkageError) {
            if (!closed.get()) failure("Moonshine çalışma zamanı yüklenemedi.")
        }
    }, "DraBorn-live-ASR").also { it.start() }

    private fun enqueue(segment: VoiceSegment) {
        if (!closed.get() && !pending.offer(segment)) {
            if (pending.poll() != null) skipped()
            if (!pending.offer(segment)) skipped()
        }
    }

    override fun push(frame: MicFrame, thermal: Int): SpeechProgress {
        if (frame.epoch != lastEpoch || frame.sequence != lastSequence + 1) {
            vad.reset()
            audio.reset()
        }
        lastEpoch = frame.epoch
        lastSequence = frame.sequence
        val filtered = audio.frame(frame)
        val probability = vad.compute(audio.detectorInput(filtered.data))
        val active = segments.push(filtered, probability, SystemClock.elapsedRealtime())
        return SpeechProgress(active, lastText, segments.lastOnset, firstTextMs)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            pending.clear()
            decode.interrupt()
            vad.release()
            runCatching { decode.join(2000) }
        }
    }
}
