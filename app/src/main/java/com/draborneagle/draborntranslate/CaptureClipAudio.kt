// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.content.Context
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

internal const val CLIP_SAMPLE_RATE = 16_000

internal object WhisperClipNative {
    init { System.loadLibrary("draborn_whisper") }
    external fun open(assets: AssetManager): Long
    external fun read(handle: Long, input: FloatArray, threads: Int): ByteArray?
    external fun stop(handle: Long)
    external fun close(handle: Long)
}

/** Streaming linear resampling with one continuous position across decoder buffers. */
internal class ClipPcmResampler(private val rate: Int, private val output: (Float) -> Unit) {
    private var frame = 0L
    private var next = 0L
    private var prior = 0f

    init { require(rate in 8_000..384_000) }

    fun push(value: Float) {
        val current = frame * CLIP_SAMPLE_RATE
        while (next <= current) {
            val fraction = ((next - current + CLIP_SAMPLE_RATE).toFloat() / CLIP_SAMPLE_RATE).coerceIn(0f, 1f)
            output(if (frame == 0L) value else prior + (value - prior) * fraction)
            next += rate
        }
        prior = value
        frame++
    }
}

internal object CaptureClipAudio {
    private const val WINDOW = 26 * CLIP_SAMPLE_RATE
    private const val OVERLAP = 2 * CLIP_SAMPLE_RATE

    fun transcribe(
        context: Context, uri: Uri, cancel: CancellationSignal, progress: (Int) -> Unit,
    ): List<ClipText> {
        val samples = File.createTempFile("clip-pcm-", ".part", context.cacheDir)
        try {
            val startMs = decode(context, uri, samples, cancel) ?: return emptyList()
            if (samples.length() < CLIP_SAMPLE_RATE / 3 * 2) return emptyList()
            cancel.throwIfCanceled()
            val handle = WhisperClipNative.open(context.assets)
            check(handle != 0L) { "Klip konuşma modeli açılamadı." }
            cancel.setOnCancelListener { WhisperClipNative.stop(handle) }
            return try {
                readWindows(samples, startMs, handle, cancel, progress)
            } finally {
                // setOnCancelListener waits for a running stop callback before the handle is freed.
                cancel.setOnCancelListener(null)
                WhisperClipNative.close(handle)
            }
        } finally {
            samples.delete()
        }
    }

    private fun readWindows(
        pcm: File, startMs: Long, handle: Long, cancel: CancellationSignal, progress: (Int) -> Unit,
    ): List<ClipText> = RandomAccessFile(pcm, "r").use { file ->
        val total = file.length() / 2
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val cues = mutableListOf<ClipText>()
        var offset = 0L
        while (offset < total) {
            cancel.throwIfCanceled()
            val count = min(WINDOW.toLong(), total - offset).toInt()
            val samples = ByteArray(count * 2)
            file.seek(offset * 2)
            file.readFully(samples)
            val pcmData = ByteBuffer.wrap(samples).asShortBuffer()
            val audio = FloatArray(count) { pcmData.get() / 32768f }
            val averagePower = audio.fold(0.0) { total, sample -> total + sample * sample } / count
            if (averagePower >= 0.000004) {
                val decoded = WhisperClipNative.read(handle, audio, threads)
                cancel.throwIfCanceled()
                checkNotNull(decoded) { "Klip sesi çözümlenemedi." }
                val time = offset * 1000 / CLIP_SAMPLE_RATE + startMs
                for (line in decoded.toString(Charsets.UTF_8).lineSequence()) {
                    val fields = line.split('\t', limit = 3)
                    if (fields.size != 3) continue
                    val start = fields[0].toLongOrNull() ?: continue
                    val end = fields[1].toLongOrNull() ?: continue
                    val source = fields[2].trim()
                    if (source.none(Char::isLetter) || source.matches(Regex("""^[\[(].*[\])]$"""))) continue
                    val stop = min(end, count * 1000L / CLIP_SAMPLE_RATE)
                    if (stop > start) cues += ClipText(time + start, time + stop, source, ClipOrigin.AUDIO)
                }
            }
            progress(((offset + count) * 100 / total).toInt())
            if (offset + count >= total) break
            offset += WINDOW - OVERLAP
        }
        cues
    }

    private fun decode(context: Context, uri: Uri, file: File, cancel: CancellationSignal): Long? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val tracks = (0 until extractor.trackCount).map { it to extractor.getTrackFormat(it) }
                .filter { (_, format) -> format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val track = tracks.firstOrNull { (_, f) ->
                f.getString(MediaFormat.KEY_LANGUAGE)?.lowercase() in listOf("en", "eng")
            } ?: tracks.firstOrNull() ?: return null
            val (index, format) = track
            extractor.selectTrack(index)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                return DataOutputStream(file.outputStream().buffered(64 * 1024)).use { output ->
                    drain(extractor, codec, format, output, cancel)
                }
            } finally {
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun drain(
        extractor: MediaExtractor, codec: MediaCodec, input: MediaFormat, file: DataOutputStream,
        cancel: CancellationSignal,
    ): Long? {
        val info = MediaCodec.BufferInfo()
        var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var rate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var converter = ClipPcmResampler(rate) { file.writeShort((it.coerceIn(-1f, 0.99997f) * 32768f).toInt()) }
        var first = -1L
        var feeding = true
        var stalls = 0
        while (stalls < 450) {
            cancel.throwIfCanceled()
            if (feeding) {
                val id = codec.dequeueInputBuffer(10_000L)
                if (id >= 0) {
                    val buffer = checkNotNull(codec.getInputBuffer(id))
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    feeding = size >= 0
                    codec.queueInputBuffer(id, 0, size.coerceAtLeast(0),
                        if (feeding) extractor.sampleTime.coerceAtLeast(0) else 0L,
                        if (feeding) 0 else MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    if (feeding) extractor.advance()
                }
            }
            when (val id = codec.dequeueOutputBuffer(info, 10_000L)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> stalls++
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    val newRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (newRate != rate) {
                        rate = newRate
                        converter = ClipPcmResampler(rate) {
                            file.writeShort((it.coerceIn(-1f, 0.99997f) * 32768f).toInt())
                        }
                    }
                }
                else -> if (id >= 0) {
                    stalls = 0
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            if (first < 0L) first = info.presentationTimeUs.coerceAtLeast(0) / 1_000
                            check(channels in 1..32) { "Klip ses kanalları okunamadı." }
                            val data = checkNotNull(codec.getOutputBuffer(id)).order(ByteOrder.LITTLE_ENDIAN)
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            val width = when (encoding) {
                                AudioFormat.ENCODING_PCM_FLOAT -> 4
                                AudioFormat.ENCODING_PCM_16BIT -> 2
                                else -> error("Klip ses biçimi desteklenmiyor.")
                            }
                            while (data.remaining() >= channels * width) {
                                var mono = 0f
                                repeat(channels) { mono += if (width == 4) data.float else data.short / 32768f }
                                converter.push(mono / channels)
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(id, false)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return first.takeIf { it >= 0 }
                }
            }
        }
        throw OperationCanceledException("Klip kod çözücüsü yanıt vermedi.")
    }
}
