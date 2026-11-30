// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

internal data class VoiceSegment(
    val samples: FloatArray,
    val startMs: Long,
    val endMs: Long,
    val voicedFrames: Int,
    val strongFrames: Int,
    val peak: Float,
    val continuation: Boolean,
    val cutOff: Boolean,
)

/** Endpoints use audio timestamps so inference load cannot change the amount of silence needed. */
internal class VoiceSegments(private val mode: LiveMode, private val report: (VoiceSegment) -> Unit) {
    private data class Sample(val frame: MicFrame, val voice: Float)

    private val lead = ArrayDeque<Sample>(12)
    private val phrase = ArrayList<Sample>(160)
    private var firstCandidate: Long? = null
    private var startedAt: Long? = null
    private var recentSpeechEnd = 0L
    private var voiced = 0
    private var strong = 0
    private var peak = 0f
    private var continuation = false
    private var epoch = Long.MIN_VALUE
    private var sequence = Long.MIN_VALUE

    var lastOnset: Long? = null
        private set

    fun push(frame: MicFrame, probability: Float, nowMs: Long): Boolean {
        if (frame.epoch != epoch || frame.sequence != sequence + 1) {
            finish(roll = false)
            reset()
            epoch = frame.epoch
        }
        sequence = frame.sequence

        val sample = Sample(frame, probability)
        val end = frame.startMs + LIVE_FRAME_MS
        val speech = probability >= if (startedAt == null) .34f else .22f
        if (startedAt == null) {
            if (speech && (firstCandidate != null || probability >= .72f)) {
                val first = firstCandidate ?: frame.startMs
                lastOnset = (nowMs - first).coerceAtLeast(0)
                startedAt = first
                phrase.addAll(lead)
                for (before in lead) {
                    if (before.frame.startMs >= first) count(before.voice)
                }
                lead.clear()
            } else {
                firstCandidate = if (speech) frame.startMs else null
                lead.addLast(sample)
                if (lead.size > 11) lead.removeFirst()
                return false
            }
        }
        phrase.add(sample)
        if (speech) {
            recentSpeechEnd = end
            count(probability)
        }

        val silence = end - recentSpeechEnd
        val duration = end - (startedAt ?: end)
        val normalEndpoint = silence >= mode.silenceMs
        val briefPause = duration >= 1650 && silence >= 160 && voiced >= 22
        if (normalEndpoint || briefPause) {
            finish(roll = false)
            return false
        }
        if (duration >= mode.maxPhraseMs) finish(roll = silence < 160)
        return silence < 160
    }

    private fun count(probability: Float) {
        voiced++
        if (probability >= .50f) strong++
        peak = maxOf(peak, probability)
    }

    private fun finish(roll: Boolean) {
        val start = startedAt ?: return
        val lastSpeech = recentSpeechEnd
        val tail = phrase.filter { it.frame.startMs < lastSpeech + 96L }
        if (tail.isNotEmpty() && ((voiced >= 3 && peak >= .38f) || (voiced >= 2 && peak >= .65f))) {
            val buffer = FloatArray(tail.sumOf { it.frame.data.size })
            var offset = 0
            for (sample in tail) {
                sample.frame.data.copyInto(buffer, offset)
                offset += sample.frame.data.size
            }
            report(VoiceSegment(buffer, start, lastSpeech, voiced, strong, peak, continuation, roll))
        }
        // A forced limit preserves the waveform at the cut. A natural pause starts a fresh phrase.
        val keep = phrase.takeLast(if (roll) 6 else 3)
        reset()
        if (roll) {
            phrase.addAll(keep)
            startedAt = lastSpeech
            recentSpeechEnd = lastSpeech
            continuation = true
        } else {
            lead.addAll(keep.filter { it.frame.startMs >= lastSpeech })
        }
    }

    private fun reset() {
        phrase.clear()
        lead.clear()
        startedAt = null
        firstCandidate = null
        recentSpeechEnd = 0L
        voiced = 0
        strong = 0
        peak = 0f
        continuation = false
    }
}

/** The detector receives a leveled signal. The decoder receives the full speech segment. */
internal class DialogueAudio(private val profile: NoiseProfile, calibration: MicCalibration?) {
    private var previous = 0f
    private var filtered = 0f
    private var gain = calibration?.gain?.coerceIn(1f, 5f) ?: 2.5f

    fun frame(frame: MicFrame): MicFrame {
        val coefficient = when (profile) {
            NoiseProfile.FAST -> .991f
            NoiseProfile.BALANCED -> .982f
            NoiseProfile.CLEAR -> .966f
        }
        val waveform = FloatArray(frame.data.size) { index ->
            val sample = frame.data[index]
            filtered = coefficient * (filtered + sample - previous)
            previous = sample
            filtered
        }
        return frame.copy(data = waveform)
    }

    fun detectorInput(audio: FloatArray): FloatArray {
        val amplitude = rms(audio)
        if (amplitude > .0018f) {
            val target = (.066f / amplitude).coerceIn(1f, 6f)
            gain += (target - gain) * if (target < gain) .24f else .07f
        }
        return FloatArray(audio.size) { (audio[it] * gain).coerceIn(-1f, 1f) }
    }

    fun reset() {
        previous = 0f
        filtered = 0f
    }

    companion object {
        fun levelSegment(segment: VoiceSegment): FloatArray {
            val audio = segment.samples
            var sum = 0.0
            var peak = 0f
            for (sample in audio) {
                sum += (sample * sample).toDouble()
                peak = maxOf(peak, abs(sample))
            }
            val average = sqrt(sum / audio.size.coerceAtLeast(1)).toFloat().coerceAtLeast(.003f)
            val gain = minOf(10f.pow(14f / 20f), .082f / average, .96f / peak.coerceAtLeast(.003f))
            if (gain in .92f..1.08f) return audio
            return FloatArray(audio.size) { audio[it] * gain }
        }
    }
}
