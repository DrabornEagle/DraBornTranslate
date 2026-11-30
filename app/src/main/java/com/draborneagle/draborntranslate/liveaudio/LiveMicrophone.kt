// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder.AudioSource
import android.os.Process
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

internal const val LIVE_SAMPLE_RATE = 16_000
internal const val LIVE_FRAME_SIZE = 512
internal const val LIVE_FRAME_MS = 32L

internal data class MicFrame(
    val data: FloatArray,
    val startMs: Long,
    val epoch: Long,
    val sequence: Long,
    val db: Float,
    val clipped: Boolean,
)

internal fun rms(samples: FloatArray): Float {
    var squares = 0.0
    for (value in samples) squares += value * value
    return sqrt(squares / samples.size.coerceAtLeast(1)).toFloat()
}

internal fun decibels(rms: Float) = (20 * log10(rms.coerceAtLeast(0.00001f))).coerceAtLeast(-90f)

internal object MicSources {
    fun candidates(context: Context, preferred: Int? = null): List<Int> {
        val audio = context.getSystemService(AudioManager::class.java)
        val raw = audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED).equals("true", true)
        return listOfNotNull(preferred, AudioSource.VOICE_RECOGNITION,
            AudioSource.UNPROCESSED.takeIf { raw }, AudioSource.MIC).distinct()
    }

    fun label(source: Int) = when (source) {
        AudioSource.UNPROCESSED -> "Ham mikrofon"
        AudioSource.VOICE_RECOGNITION -> "Konuşma tanıma"
        else -> "Telefon mikrofonu"
    }
}

internal class LiveMicrophone(
    private val context: Context,
    private val onStatus: (Int?, String) -> Unit,
) : AutoCloseable {
    private val ended = AtomicBoolean()
    private val losses = AtomicLong()
    private val recordingLock = Any()
    private val audio = context.getSystemService(AudioManager::class.java)
    private var recording: AudioRecord? = null
    private var generation = 0L
    private var sequence = 0L
    private var thread: Thread? = null
    private val queue = ArrayBlockingQueue<MicFrame>(24)
    val lostFrames: Long get() = losses.get()

    fun start(source: Int?) {
        thread = Thread({ record(source) }, "DraBorn-microphone").also { it.start() }
    }

    fun next() = queue.poll(150, TimeUnit.MILLISECONDS)

    private fun record(preferred: Int?) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val sources = MicSources.candidates(context, preferred)
        var used = 0
        while (!ended.get()) {
            var current: AudioRecord? = null
            try {
                for (attempt in sources.indices) {
                    val candidate = sources[(used + attempt) % sources.size]
                    current = open(listOf(candidate))
                    if (current != null) {
                        used = (used + attempt) % sources.size
                        break
                    }
                }
                val input = current ?: throw IOException("Mikrofon açılamadı.")
                val source = sources[used]
                onStatus(source, (input.sampleRate / 1000).toString() + " kHz")
                consume(input, source)
            } catch (_: SecurityException) {
                if (!ended.get()) onStatus(null, "Mikrofon izni gerekli.")
                return
            } catch (error: Exception) {
                if (ended.get()) return
                onStatus(null, error.message ?: "Mikrofon geri bekleniyor.")
                used = (used + 1) % sources.size
            } finally {
                release(current)
            }
            queue.clear()
            generation++
            if (!ended.get()) SystemClock.sleep(700)
        }
    }

    private fun consume(input: AudioRecord, source: Int) {
        val rate = input.sampleRate
        val captureSize = rate * LIVE_FRAME_MS.toInt() / 1000
        val sample = ShortArray(captureSize)
        val converter = Downsample(rate)
        val timestamp = AudioTimestamp()
        val bootDelta = (SystemClock.elapsedRealtimeNanos() - System.nanoTime()) / 1_000_000
        var count = 0
        var consumed = 0L
        var lastTime = SystemClock.elapsedRealtime()
        var lastTimestamp = lastTime
        var silenced = false
        var liveStart = lastTime
        while (!ended.get()) {
            val read = input.read(sample, count, captureSize - count, AudioRecord.READ_NON_BLOCKING)
            val now = SystemClock.elapsedRealtime()
            if (read < 0) throw IOException("Mikrofon kesildi. Yeniden bağlanılıyor.")
            if (read == 0) {
                if (now - lastTime > 1100) throw IOException("Mikrofondan ses verisi bekleniyor.")
                SystemClock.sleep(5)
                continue
            }
            lastTime = now
            count += read
            if (count < captureSize) continue
            count = 0
            consumed += captureSize
            if (now - lastTimestamp >= 350) {
                lastTimestamp = now
                val active = input.activeRecordingConfiguration
                val route = input.routedDevice
                if (route != null && route.type != AudioDeviceInfo.TYPE_BUILTIN_MIC)
                    throw IOException("Telefonun dahili mikrofonu bekleniyor.")
                val wasSilenced = active?.isClientSilenced == true ||
                    audio.mode in setOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_RINGTONE)
                if (wasSilenced != silenced) {
                    generation++
                    queue.clear()
                    silenced = wasSilenced
                    if (silenced) onStatus(null, "Mikrofon başka bir uygulamada veya aramada kullanılıyor.")
                    else onStatus(source, (rate / 1000).toString() + " kHz")
                }
                if (input.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    val capturedAt = timestamp.nanoTime / 1_000_000 + bootDelta
                    val ahead = timestamp.framePosition - consumed
                    if (ahead > input.bufferSizeInFrames + captureSize * 2L) {
                        losses.addAndGet((ahead / captureSize).coerceAtLeast(1))
                        throw IOException("Mikrofon tamponu yenileniyor.")
                    }
                    val start = capturedAt - timestamp.framePosition * 1000 / rate
                    if (abs(start - liveStart) < 350) liveStart = start
                }
            }
            if (silenced) continue
            val data = converter.convert(sample)
            val measured = (liveStart + (consumed - captureSize) * 1000 / rate).coerceIn(now - 190, now)
            offer(MicFrame(data, measured, generation, sequence++, decibels(rms(data)), sample.any { abs(it.toInt()) >= 32510 }))
        }
    }

    private fun offer(frame: MicFrame) {
        if (queue.offer(frame)) return
        if (queue.poll() != null) losses.incrementAndGet()
        queue.offer(frame)
    }

    @SuppressLint("MissingPermission")
    fun open(sources: List<Int>): AudioRecord? {
        for (source in sources) for (rate in intArrayOf(16_000, 48_000)) {
            if (ended.get()) return null
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min < 1) continue
            var built: AudioRecord? = null
            try {
                val input = AudioRecord.Builder().setAudioSource(source)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(min * 2, rate * 2 / 8)).build()
                built = input
                if (input.state != AudioRecord.STATE_INITIALIZED) { release(input); continue }
                val mic = audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                if (mic != null) input.setPreferredDevice(mic)
                synchronized(recordingLock) {
                    if (!ended.get()) {
                        input.startRecording()
                        if (input.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            recording = input
                            return input
                        }
                    }
                }
            } catch (error: SecurityException) {
                release(built)
                throw error
            } catch (_: IllegalArgumentException) {
                // Try the next supported sample rate or audio source.
            } catch (_: IllegalStateException) {
                // The device may be switching audio routes.
            } catch (_: UnsupportedOperationException) {
                // The device may advertise a source it cannot initialize.
            }
            release(built)
        }
        return null
    }

    fun release(input: AudioRecord?) {
        if (input == null) return
        synchronized(recordingLock) {
            if (recording === input) recording = null
            runCatching { input.stop() }
            input.release()
        }
    }

    fun interrupted(input: AudioRecord): Boolean = input.activeRecordingConfiguration?.isClientSilenced == true ||
        input.routedDevice?.let { it.type != AudioDeviceInfo.TYPE_BUILTIN_MIC } == true

    override fun close() {
        ended.set(true)
        synchronized(recordingLock) { runCatching { recording?.stop() } }
        queue.clear()
    }

    fun await() { thread?.join(1800) }

    internal class Downsample(private val rate: Int) {
        // A symmetric nine-tap low-pass FIR precedes decimation from 48 kHz.
        private val bank = floatArrayOf(.016f, .047f, .106f, .192f, .278f, .192f, .106f, .047f, .016f)
        private val prior = FloatArray(bank.size)
        private var position = 0

        fun convert(samples: ShortArray): FloatArray {
            if (rate == LIVE_SAMPLE_RATE) return FloatArray(samples.size) { samples[it] / 32768f }
            return FloatArray(samples.size / 3) { index ->
                for (offset in 0..2) {
                    prior[position] = samples[index * 3 + offset] / 32768f
                    position = (position + 1) % prior.size
                }
                var result = 0f
                for (tap in bank.indices) result += prior[(position + tap) % prior.size] * bank[tap]
                result
            }
        }
    }
}
