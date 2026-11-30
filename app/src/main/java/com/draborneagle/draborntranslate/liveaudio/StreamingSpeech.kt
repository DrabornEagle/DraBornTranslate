// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.sqrt

internal fun openVoiceDetector(context: Context) = Vad(
    assetManager = context.assets,
    config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
        model = "live-audio/silero_vad.onnx", windowSize = LIVE_FRAME_SIZE,
    )),
)

internal data class SpeechPhrase(
    val text: String,
    val probability: Float?,
    val raw: FloatArray,
    val startMs: Long,
    val endMs: Long,
    val strongFrames: Int,
    val voicedFrames: Int,
    val peakVoice: Float,
    val continuation: Boolean,
    val reviewed: Boolean = false,
    val brokenStart: Boolean = false,
    val cutOff: Boolean = false,
    val direct: Boolean = false,
)

internal data class SpeechProgress(
    val talking: Boolean,
    val stable: String,
    val onsetMs: Long?,
    val firstPartialMs: Long?,
)

internal class StreamingSpeech(
    private val context: Context,
    model: SpeechModel,
    private val options: LiveOptions,
    private val output: (SpeechPhrase) -> Unit,
) : LiveSpeech {
    private val recognizer = createRecognizer(context, model, options)
    private val vad = try {
        openVoiceDetector(context)
    } catch (error: Throwable) {
        recognizer.release()
        throw error
    }
    private val cleaner = VoiceCleaner(context, options)
    private data class Sample(val frame: MicFrame, val leveled: FloatArray, val chance: Float)
    private val rewind = ArrayDeque<Sample>()
    private val current = ArrayList<Sample>()
    private var stream: OnlineStream? = null
    private var voiceAt = 0L
    private var firstVoice = 0L
    private var endVoice = 0L
    private var firstPartial: Long? = null
    private var onset: Long? = null
    private var streak = 0
    private var voiced = 0
    private var strong = 0
    private var peakVoice = 0f
    private var steadyText = ""
    private var lastText = ""
    private var newTextTime = 0L
    private var lastQuery = 0L
    private var epoch = Long.MIN_VALUE
    private var sequence = -1L
    private var continued = false

    override fun push(frame: MicFrame, thermal: Int): SpeechProgress {
        if (epoch != frame.epoch || (sequence >= 0 && frame.sequence != sequence + 1)) {
            stream?.let { finalize(it, false) }
            reset()
            epoch = frame.epoch
        }
        sequence = frame.sequence
        val raw = cleaner.level(frame)
        val likelihood = vad.compute(raw)
        val active = SpeechEvidence.audible(likelihood, frame.db, cleaner.floor, stream != null)
        val sample = Sample(frame, raw, likelihood)
        cleaner.learn(frame, likelihood)
        if (active) {
            if (streak == 0) voiceAt = frame.startMs
            streak = (streak + 1).coerceAtMost(4)
        } else streak = 0

        if (stream == null && active && (streak >= 2 || likelihood >= .74f || continued)) {
            firstPartial = null
            firstVoice = voiceAt
            endVoice = frame.startMs + LIVE_FRAME_MS
            onset = (SystemClock.elapsedRealtime() - firstVoice).coerceAtLeast(0)
            val newStream = recognizer.createStream()
            stream = newStream
            for (before in rewind) {
                current.add(before)
                newStream.acceptWaveform(before.leveled, LIVE_SAMPLE_RATE)
                if (before.frame.startMs >= firstVoice) countVoice(before.chance)
            }
            rewind.clear()
        }
        val openStream = stream
        val observed = if (openStream == null) {
            addRewind(sample)
            if (continued && frame.startMs - endVoice > 320L) continued = false
            SpeechProgress(false, "", onset, firstPartial)
        } else {
            if (active) {
                countVoice(likelihood)
                endVoice = frame.startMs + LIVE_FRAME_MS
            }
            val congested = SystemClock.elapsedRealtime() - frame.startMs > 165
            val cleaned = cleaner.denoise(raw, likelihood, thermal, congested)
            current.add(sample)
            openStream.acceptWaveform(cleaned, LIVE_SAMPLE_RATE)
            decode(openStream)
            val span = frame.startMs + LIVE_FRAME_MS - firstVoice
            val silence = frame.startMs + LIVE_FRAME_MS - endVoice
            if (span - lastQuery >= 128) {
                lastQuery = span
                val text = recognizer.getResult(openStream).text.trim()
                if (text.isNotEmpty() && firstPartial == null) firstPartial =
                    (SystemClock.elapsedRealtime() - firstVoice).coerceAtLeast(0)
                if (text.isNotEmpty() && text != lastText) {
                    steadyText = stableWords(lastText, text)
                    lastText = text
                    newTextTime = frame.startMs
                } else if (text.isNotEmpty() && frame.startMs - newTextTime >= 210) steadyText = text
            }
            val words = steadyText.split(' ').count(String::isNotEmpty)
            val incomplete = DialogueEvidence.needsEnding(lastText)
            val condition = DialogueEvidence.startsCondition(lastText)
            val breakNotice = span >= 1550 && silence >= 128 && words >= 5 && !incomplete && !condition
            val deadline = options.mode.maxPhraseMs + if ((incomplete || condition) && !congested &&
                thermal < PowerManager.THERMAL_STATUS_SEVERE) 1150 else 0
            val closingSilence = options.mode.silenceMs + when {
                incomplete -> 220
                condition -> 144
                lastText.isEmpty() && voiced >= 4 -> 64
                else -> 0
            }
            if (silence >= closingSilence || breakNotice || span >= deadline) {
                val rollsOver = silence < 112 && span >= deadline
                finalize(openStream, rollsOver)
                SpeechProgress(false, "", onset, firstPartial)
            } else SpeechProgress(active || silence < 160, steadyText, onset, firstPartial)
        }
        return observed
    }

    private fun decode(active: OnlineStream) {
        while (recognizer.isReady(active)) recognizer.decode(active)
    }

    private fun countVoice(chance: Float) {
        voiced++
        if (chance >= .55f) strong++
        peakVoice = maxOf(chance, peakVoice)
    }

    private fun finalize(active: OnlineStream, rollsOver: Boolean) {
        try {
            val tail = cleaner.tail()
            if (tail.isNotEmpty()) active.acceptWaveform(tail, LIVE_SAMPLE_RATE)
            active.acceptWaveform(tailPadding, LIVE_SAMPLE_RATE)
            active.inputFinished()
            decode(active)
            val result = recognizer.getResult(active)
            val text = result.text.trim()
            val probability = result.ysProbs.takeIf { it.isNotEmpty() && it.all(Float::isFinite) }
                ?.let { exp(it.average()).toFloat().coerceIn(0f, 1f) }
            if (voiced >= 2 && (text.isNotBlank() || voiced >= 4 && peakVoice >= .37f)) {
                val audio = current.takeWhile { it.frame.startMs <= endVoice + 95 }
                val clean = LiveLanguage.clean(text)
                val broken = DialogueEvidence.brokenStart(clean, result.tokens.firstOrNull())
                val raw = if (!broken && SpeechEvidence.recognized(clean, probability, voiced, strong, peakVoice)) FloatArray(0)
                else FloatArray(audio.size * LIVE_FRAME_SIZE).also { out ->
                    audio.forEachIndexed { index, sample -> sample.leveled.copyInto(out, index * LIVE_FRAME_SIZE) }
                }
                output(SpeechPhrase(text, probability, raw, firstVoice, endVoice, strong, voiced, peakVoice, continued,
                    brokenStart = broken, cutOff = rollsOver))
            }
            if (rollsOver) current.takeLast(7).forEach { sample ->
                if (sample.frame.startMs > endVoice - 230) addRewind(sample)
            }
        } finally {
            active.release()
            stream = null
            current.clear()
        }
        continued = rollsOver
        streak = 0
        lastQuery = 0
        lastText = ""
        steadyText = ""
        voiced = 0
        strong = 0
        peakVoice = 0f
    }

    private fun addRewind(sample: Sample) {
        if (rewind.size == 13) rewind.removeFirst()
        rewind.addLast(sample)
    }

    private fun reset() {
        stream?.release()
        stream = null
        current.clear()
        rewind.clear()
        cleaner.reset()
        vad.reset()
        firstPartial = null
        onset = null
        streak = 0
        voiced = 0
        strong = 0
        peakVoice = 0f
        lastQuery = 0
        lastText = ""
        steadyText = ""
        continued = false
    }

    override fun close() {
        stream?.release()
        cleaner.close()
        vad.release()
        recognizer.release()
    }

    companion object {
        // The compact Zipformer's last encoder block can still hold the last spoken word.
        private val tailPadding = FloatArray(8000)

        private fun stableWords(previous: String, current: String): String =
            previous.split(' ').zip(current.split(' ')).takeWhile { (a, b) -> a == b }
                .map { it.first }.dropLast(1).joinToString(" ")

        private fun createRecognizer(context: Context, model: SpeechModel, options: LiveOptions): OnlineRecognizer {
            val directory = LiveModels.directory(context, model)
            fun path(name: String) = File(directory, name).absolutePath
            val hotwords = options.mode == LiveMode.QUALITY && model.id == "zipformer-quality"
            val vocabulary = if (hotwords) File(context.cacheDir, "live-zipformer-en.vocab").also { file ->
                context.assets.open("live-audio/zipformer-en.vocab").use { input ->
                    file.outputStream().use(input::copyTo)
                }
            }.absolutePath else ""
            val config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = LIVE_SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(encoder = path("encoder.onnx"),
                        decoder = path("decoder.onnx"), joiner = path("joiner.onnx")),
                    tokens = path("tokens.txt"), numThreads = 2.coerceAtMost(Runtime.getRuntime().availableProcessors()),
                    modelingUnit = if (hotwords) "bpe" else "",
                    bpeVocab = vocabulary,
                ),
                decodingMethod = if (hotwords) "modified_beam_search" else "greedy_search",
                maxActivePaths = 3,
                hotwordsScore = 1.35f,
                enableEndpoint = false,
            )
            if (!hotwords) return OnlineRecognizer(config = config)
            val words = File(context.cacheDir, "live-gta-hotwords.txt")
            words.writeText(LiveLanguage.properNames.joinToString("\n") { it.uppercase(java.util.Locale.US) })
            return OnlineRecognizer(config = config.copy(hotwordsFile = words.absolutePath))
        }
    }
}

private class VoiceCleaner(context: Context, options: LiveOptions) : AutoCloseable {
    private val profile = options.noise
    private val holdGain = options.microphone?.gain ?: 2.2f
    var floor = options.microphone?.floorDb ?: -58f
        private set
    private var gain = holdGain
    private var prior = 0f
    private var high = 0f
    private var badFrames = 0
    private var bypass = 0
    private var filteredFrames = 0
    private var inputOffset = 0
    private val delay = ArrayDeque<FloatArray>()
    private val denoiser = if (profile == NoiseProfile.FAST) null else runCatching {
        OnlineSpeechDenoiser(assetManager = context.assets, config = OnlineSpeechDenoiserConfig(
            model = OfflineSpeechDenoiserModelConfig(
                gtcrn = OfflineSpeechDenoiserGtcrnModelConfig("live-audio/gtcrn_simple.onnx"), numThreads = 1,
            ),
        ))
    }.getOrNull()

    fun level(frame: MicFrame): FloatArray {
        var energy = 0f
        var peak = 0f
        val leveled = FloatArray(frame.data.size) { i ->
            val sample = frame.data[i]
            high = .972f * (high + sample - prior)
            prior = sample
            energy += high * high
            peak = maxOf(peak, abs(high))
            high
        }
        val level = sqrt(energy / leveled.size).coerceAtLeast(.001f)
        val boost = if (frame.db > maxOf(floor - 2f, -70f)) (.057f / level).coerceIn(.65f, 6.5f) else holdGain
        val goal = if (frame.clipped) .75f else boost
        gain += (goal - gain) * if (goal < gain) .26f else .21f
        val safe = minOf(gain, .96f / peak.coerceAtLeast(.001f))
        for (i in leveled.indices) leveled[i] *= safe
        return leveled
    }

    fun learn(frame: MicFrame, probability: Float) {
        if (probability < .18f && !frame.clipped) {
            val difference = frame.db.coerceIn(-80f, -25f) - floor
            floor += difference * if (difference < 0) .048f else .013f
        }
    }

    fun denoise(raw: FloatArray, likelihood: Float, thermal: Int, congested: Boolean): FloatArray {
        if (denoiser == null || congested || thermal >= PowerManager.THERMAL_STATUS_SEVERE || bypass > 0 ||
            profile == NoiseProfile.BALANCED && floor < -51f && filteredFrames == 0) {
            if (bypass > 0) bypass--
            return if (filteredFrames > 0) tail() + raw else raw
        }
        delay.addLast(raw)
        filteredFrames++
        val result = try { denoiser.run(raw, LIVE_SAMPLE_RATE).samples } catch (_: RuntimeException) {
            bypass = 1000
            return tail()
        }
        if (result.isEmpty() && delay.size <= 3) return result
        val pending = delay.sumOf { it.size } - inputOffset
        if (result.size > pending || delay.size > 3) {
            bypass = 180
            return tail()
        }
        val aligned = takeRaw(result.size)
        if (likelihood > .65f && rms(result) < rms(aligned) * .20f) badFrames++ else badFrames = 0
        if (badFrames >= 4) {
            bypass = 210
            return aligned + tail()
        }
        val mix = if (profile == NoiseProfile.CLEAR) .67f else .43f
        return FloatArray(result.size) { i -> result[i] * mix + aligned[i] * (1f - mix) }
    }

    private fun takeRaw(count: Int): FloatArray {
        val output = FloatArray(count)
        var position = 0
        while (position < count) {
            val chunk = delay.first()
            val copied = minOf(count - position, chunk.size - inputOffset)
            chunk.copyInto(output, position, inputOffset, inputOffset + copied)
            position += copied
            inputOffset += copied
            if (inputOffset == chunk.size) {
                delay.removeFirst()
                inputOffset = 0
            }
        }
        return output
    }

    fun tail(): FloatArray {
        if (filteredFrames == 0) return FloatArray(0)
        val buffered = takeRaw(delay.sumOf { it.size } - inputOffset)
        resetFilter()
        return buffered
    }

    private fun resetFilter() {
        denoiser?.reset()
        delay.clear()
        inputOffset = 0
        filteredFrames = 0
        badFrames = 0
    }

    fun reset() {
        prior = 0f
        high = 0f
        bypass = 0
        resetFilter()
    }

    override fun close() { denoiser?.release() }
}
