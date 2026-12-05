// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

internal data class SpokenLine(val english: String, val startMs: Long, val endMs: Long)
internal data class SpeechMeter(val db: Float, val talking: Boolean, val clipped: Boolean)
internal data class SpeechReview(val line: SpokenLine, val audio: FloatArray, val epoch: Long)

/** Consumes every microphone frame. VAD provides end-of-phrase evidence, without gating the audio. */
internal class PortalSpeechRecognizer(
    context: Context,
    gta: Boolean,
    private val review: ((SpeechReview) -> Unit)? = null,
    private val output: (SpokenLine) -> Unit,
) : AutoCloseable {
    private val speech = openRecognizer(context, gta)
    private val vad = try {
        Vad(context.assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
            model = "live-audio/silero_vad.onnx", windowSize = LIVE_FRAME_SIZE,
        )))
    } catch (error: Throwable) {
        speech.release()
        throw error
    }
    private var stream: OnlineStream? = null
    private var epoch = Long.MIN_VALUE
    private var sequence = -1L
    private var began = 0L
    private var voiceAt = 0L
    private var firstVoice: Long? = null
    private var strongFrames = 0
    private var peak = 0f
    private var levelPeak = -90f
    private var result: OnlineRecognizerResult? = null
    private var highPass = 0f
    private var previousSample = 0f
    private var gain = 1f
    private val phraseAudio = review?.let { FloatArray((MAX_PHRASE_MS / LIVE_FRAME_MS + 70).toInt() * LIVE_FRAME_SIZE) }
    private var sampleCount = 0

    fun push(frame: MicFrame): SpeechMeter {
        if (epoch != frame.epoch || sequence + 1 != frame.sequence) {
            reset()
            epoch = frame.epoch
        }
        sequence = frame.sequence

        val active = stream ?: speech.createStream().also {
            stream = it
            began = frame.startMs
        }
        val at = frame.startMs + LIVE_FRAME_MS
        val samples = level(frame)
        phraseAudio?.let { audio ->
            if (sampleCount + samples.size <= audio.size) {
                samples.copyInto(audio, sampleCount)
                sampleCount += samples.size
            }
        }
        val probability = vad.compute(samples)
        val voice = frame.db > -76f && probability >= .20f
        if (voice) {
            if (firstVoice == null) firstVoice = frame.startMs
            voiceAt = at
            if (probability >= .26f) strongFrames++
        }
        peak = maxOf(peak, probability)
        levelPeak = maxOf(levelPeak, frame.db)

        active.acceptWaveform(samples, LIVE_SAMPLE_RATE)
        if (decode(active)) result = speech.getResult(active)

        val hypothesis = result?.text.orEmpty()
        val tail = when {
            hypothesis.isBlank() -> 384L
            incomplete(hypothesis) -> 448L
            else -> 256L
        }
        val quiet = if (firstVoice != null) at - voiceAt >= tail else speech.isEndpoint(active)
        val phraseEnded = (hypothesis.isNotBlank() || strongFrames >= 3) &&
            (quiet || at - (firstVoice ?: began) >= MAX_PHRASE_MS)
        val talking = voice || voiceAt != 0L && at - voiceAt < 160L
        if (phraseEnded) finish(active, at)
        else if (hypothesis.isBlank() && at - began >= 1_320L && at - voiceAt >= 512L) {
            if (levelPeak >= -64f) finish(active, at) else releaseStream()
        }
        return SpeechMeter(frame.db, talking, frame.clipped)
    }

    private fun level(frame: MicFrame): FloatArray {
        val filtered = FloatArray(frame.data.size) { index ->
            val raw = frame.data[index]
            highPass = .976f * (highPass + raw - previousSample)
            previousSample = raw
            highPass
        }
        val signal = rms(filtered)
        val desired = (.065f / signal.coerceAtLeast(.003f)).coerceIn(1f, 5f)
            .coerceAtMost(.93f / (filtered.maxOfOrNull { abs(it) } ?: 1f).coerceAtLeast(.001f))
        if (frame.db in -76f..-12f) gain += (desired - gain) * if (desired < gain) .45f else .12f
        else gain += (1f - gain) * .25f
        for (i in filtered.indices) filtered[i] = (filtered[i] * gain).coerceIn(-1f, 1f)
        return filtered
    }

    private fun finish(active: OnlineStream, at: Long) {
        // Complete the final encoder block without waiting for more room noise.
        active.acceptWaveform(encoderTail, LIVE_SAMPLE_RATE)
        active.inputFinished()
        decode(active)
        val recognized = speech.getResult(active)
        val clean = LiveLanguage.clean(recognized.text)
        val voiceEvidence = strongFrames >= 3 && peak >= .30f
        val scores = recognized.ysProbs
        val confidence = if (scores.isNotEmpty() && scores.all(Float::isFinite)) exp(scores.average()) else 0.0
        val decoderEvidence = levelPeak >= -64f && confidence >= .64
        if (clean != null && (voiceEvidence || decoderEvidence)) {
            val start = firstVoice ?: began
            val end = voiceAt.takeIf { it > start } ?: at
            val line = SpokenLine(punctuate(clean), start, end)
            val suspect = LiveLanguage.needsSpeechReview(clean)
            val lowConfidence = scores.size >= 6 && confidence < .50 &&
                scores.count { it < -1.5f } * 3 >= scores.size
            if ((suspect || lowConfidence) && review != null && phraseAudio != null && voiceEvidence) {
                val offset = ((start - began - 160L).coerceAtLeast(0L) * LIVE_SAMPLE_RATE / 1000L)
                    .toInt().coerceAtMost(sampleCount)
                if (sampleCount - offset >= LIVE_SAMPLE_RATE / 3) {
                    review.invoke(SpeechReview(line, phraseAudio.copyOfRange(offset, sampleCount), epoch))
                }
            } else if (!suspect) {
                output(line)
            }
        }
        releaseStream()
    }

    private fun decode(active: OnlineStream): Boolean {
        var updated = false
        while (speech.isReady(active)) {
            speech.decode(active)
            updated = true
        }
        return updated
    }

    private fun releaseStream() {
        stream?.release()
        stream = null
        result = null
        firstVoice = null
        voiceAt = 0L
        strongFrames = 0
        peak = 0f
        levelPeak = -90f
        sampleCount = 0
    }

    private fun reset() {
        releaseStream()
        vad.reset()
        gain = 1f
        previousSample = 0f
        highPass = 0f
    }

    override fun close() {
        releaseStream()
        try {
            vad.release()
        } finally {
            speech.release()
        }
    }

    companion object {
        private const val MAX_PHRASE_MS = 7_200L
        private val encoderTail = FloatArray(7_680)
        private val unfinished = Regex("\\b(?:a|an|the|my|your|our|their|and|or|but|because|unless|when)$")
        private val question = Regex(
            "^(?:why not|(?:do|does|did|can|could|would|should|will|have|has|had|are|were|is|was) " +
                "(?:you|we|they|i|he|she|it|there)|(?:who|what|where|when|how|why) " +
                "(?:is|are|was|were|did|do|does|can|could|would|should|will|have|has|long|much|many))\\b",
            RegexOption.IGNORE_CASE,
        )

        private fun incomplete(text: String) = unfinished.containsMatchIn(text.trim().lowercase(Locale.US))

        internal fun punctuate(text: String): String = when {
            text.lastOrNull() in listOf('.', '!', '?') -> text
            question.containsMatchIn(text) -> "$text?"
            else -> "$text."
        }

        private fun openRecognizer(context: Context, gta: Boolean): OnlineRecognizer {
            fun path(name: String) = "live-voice/$name"
            return OnlineRecognizer(context.assets, OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = LIVE_SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(path("encoder.onnx"), path("decoder.onnx"), path("joiner.onnx")),
                    tokens = path("tokens.txt"),
                    numThreads = minOf(Runtime.getRuntime().availableProcessors(), 2),
                    modelingUnit = if (gta) "bpe" else "",
                    bpeVocab = if (gta) "live-audio/zipformer-en.vocab" else "",
                ),
                endpointConfig = EndpointConfig(
                    rule1 = EndpointRule(false, .82f, 0f),
                    rule2 = EndpointRule(true, .34f, 0f),
                    rule3 = EndpointRule(false, 0f, MAX_PHRASE_MS / 1000f),
                ),
                decodingMethod = "modified_beam_search",
                maxActivePaths = 4,
                hotwordsFile = if (gta) path("gta-names.txt") else "",
                hotwordsScore = 0.9f,
            ))
        }
    }
}
