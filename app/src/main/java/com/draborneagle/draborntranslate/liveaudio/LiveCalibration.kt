// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.media.AudioRecord
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.Vad
import kotlin.math.abs
import kotlin.math.pow

internal class LiveCalibration(private val context: Context, private val run: Long) : AutoCloseable {
    private data class Signal(val db: Float, val speech: Float, val clip: Boolean)
    private data class Probe(val source: Int, val quiet: Float, val voice: Float, val coverage: Float, val clips: Float) {
        val quality = (voice - quiet).coerceIn(0f, 40f) + coverage * 28 - clips * 240 -
            (if (voice < -48) (-48 - voice) * 2 else 0f)
    }

    @Volatile private var stopped = false
    private val microphone = LiveMicrophone(context) { _, _ -> }

    fun run(): MicCalibration? {
        val sources = MicSources.candidates(context)
        val vad = openVoiceDetector(context)
        try {
            LiveSession.update(run) { it.copy(note = "Portal sesini kıs. Ortam gürültüsü ölçülüyor.") }
            if (!waitFor(1700)) return null
            val background = sources.associateWith { source ->
                collect(source, 650, vad).map(Signal::db).sorted().let { levels ->
                    levels.getOrNull(levels.size / 2) ?: -62f
                }
            }
            LiveSession.update(run) { it.copy(note = "Portal’ın sesini aç ve konuşma olan bir sahneyi oynat.") }
            if (!waitFor(2400)) return null
            val candidates = sources.mapNotNull { source ->
                if (stopped) return null
                LiveSession.update(run) { it.copy(note = MicSources.label(source) + " deneniyor. Konuşmayı açık tut.") }
                val readings = collect(source, 2000, vad)
                val voice = readings.filter { it.speech >= .44f }.map(Signal::db).sorted()
                if (readings.size < 10 || voice.size < 5) null else Probe(source, background.getValue(source),
                    voice[voice.size / 2], voice.size.toFloat() / readings.size, readings.count(Signal::clip).toFloat() / readings.size)
            }
            val best = candidates.maxByOrNull(Probe::quality) ?: return null
            val signal = best.voice - best.quiet
            val messages = when {
                best.clips > .02 -> "Mikrofon sesi çok yüksek."
                best.voice < -48 -> "Portal sesini biraz yükselt. Telefonu Portal’a biraz yaklaştır."
                signal < 9 -> "Ortam gürültüsü yüksek."
                signal >= 24 -> "Ses kalitesi mükemmel."
                else -> "Ses kalitesi iyi."
            }
            val filter = if (signal < 13 || best.quiet >= -37f) NoiseProfile.CLEAR else NoiseProfile.BALANCED
            val gain = 10f.pow((-24f - best.voice) / 20f).coerceIn(.55f, 3f)
            return MicCalibration(best.source, gain, best.quiet.coerceIn(-80f, -20f), messages, filter)
        } finally {
            vad.release()
        }
    }

    private fun collect(source: Int, time: Long, vad: Vad): List<Signal> {
        val input = microphone.open(listOf(source)) ?: return emptyList()
        try {
            vad.reset()
            val count = input.sampleRate * LIVE_FRAME_MS.toInt() / 1000
            val buffer = ShortArray(count)
            val convert = LiveMicrophone.Downsample(input.sampleRate)
            val samples = ArrayList<Signal>()
            var filled = 0
            val until = SystemClock.elapsedRealtime() + time
            while (!stopped && SystemClock.elapsedRealtime() < until) {
                val read = input.read(buffer, filled, count - filled, AudioRecord.READ_NON_BLOCKING)
                if (read < 0 || microphone.interrupted(input)) break
                if (read == 0) { SystemClock.sleep(6); continue }
                filled += read
                if (filled < count) continue
                filled = 0
                val raw = convert.convert(buffer)
                val db = decibels(rms(raw))
                val clipping = buffer.any { abs(it.toInt()) >= 32510 }
                val chance = vad.compute(raw)
                samples.add(Signal(db, chance, clipping))
                if (samples.size % 4 == 0) LiveSession.update(run) { it.copy(rmsDb = db, clipped = clipping, voice = chance >= .44f) }
            }
            return samples
        } finally {
            microphone.release(input)
        }
    }

    private fun waitFor(duration: Long): Boolean {
        val until = SystemClock.elapsedRealtime() + duration
        while (!stopped && SystemClock.elapsedRealtime() < until) SystemClock.sleep(85)
        return !stopped
    }

    override fun close() {
        stopped = true
        microphone.close()
    }
}
