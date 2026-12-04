// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_MS
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_SIZE
import com.draborneagle.draborntranslate.liveaudio.LIVE_SAMPLE_RATE
import com.draborneagle.draborntranslate.liveaudio.MicFrame
import com.draborneagle.draborntranslate.liveaudio.MissionSpeechIndex
import com.draborneagle.draborntranslate.liveaudio.PortalSpeechRecognizer
import com.draborneagle.draborntranslate.liveaudio.SpokenLine
import com.draborneagle.draborntranslate.liveaudio.decibels
import com.draborneagle.draborntranslate.liveaudio.rms
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveSpeechPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun quietSpeechIsRecognizedWithTheGtaEngine() {
        val mono = readFixture()
        val output = ArrayList<SpokenLine>()
        PortalSpeechRecognizer(context, true) { output.add(it) }.use { recognizer ->
            feed(recognizer, mono, .17f)
        }
        val heard = output.joinToString(" ") { it.english }
        assertTrue("Recognized: $heard", heard.contains("yellow lamps", ignoreCase = true))
        assertTrue("Recognized: $heard", heard.contains("light up", ignoreCase = true))
        assertTrue(output.zipWithNext().all { (previous, next) -> previous.endMs <= next.endMs })
    }

    @Test fun roomNoiseDoesNotGenerateSubtitles() {
        val output = ArrayList<SpokenLine>()
        PortalSpeechRecognizer(context, false) { output.add(it) }.use { recognizer ->
            feed(recognizer, FloatArray(LIVE_SAMPLE_RATE * 2), 0f)
        }
        assertTrue(output.isEmpty())
    }

    @Test fun shippedMissionArchiveIsAvailableToSpeech() {
        assertFalse(MissionSpeechIndex.load(context).isEmpty)
    }

    private fun feed(recognizer: PortalSpeechRecognizer, mono: FloatArray, scale: Float) {
        val start = SystemClock.elapsedRealtime()
        val frames = mono.size / LIVE_FRAME_SIZE + 64
        for (index in 0 until frames) {
            val samples = FloatArray(LIVE_FRAME_SIZE) { offset ->
                val time = index * LIVE_FRAME_SIZE + offset - 12 * LIVE_FRAME_SIZE
                val noise = (.001 * sin(time * 2 * PI * 105 / LIVE_SAMPLE_RATE)).toFloat()
                noise + (mono.getOrNull(time) ?: 0f) * scale
            }
            recognizer.push(MicFrame(samples, start + index * LIVE_FRAME_MS, 1, index.toLong(),
                decibels(rms(samples)), false))
        }
    }

    private fun readFixture(): FloatArray {
        val bytes = instrumentation.context.assets.open("live-voice/speech.wav").use { it.readBytes() }
        val reader = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        check(reader.getShort(22).toInt() == 1 && reader.getShort(34).toInt() == 16)
        check(reader.getInt(24) == LIVE_SAMPLE_RATE)
        var offset = 12
        while (reader.getInt(offset) != 0x61746164) {
            val size = reader.getInt(offset + 4)
            offset += 8 + size + size % 2
        }
        val count = reader.getInt(offset + 4) / 2
        val data = offset + 8
        return FloatArray(count) { reader.getShort(data + it * 2) / 32768f }
    }
}
