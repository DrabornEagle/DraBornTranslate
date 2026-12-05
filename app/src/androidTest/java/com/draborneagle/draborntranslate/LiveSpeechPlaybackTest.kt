// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.draborneagle.draborntranslate.liveaudio.AudioEngine
import com.draborneagle.draborntranslate.liveaudio.AudioSubtitle
import com.draborneagle.draborntranslate.liveaudio.AudioTranslationSession
import com.draborneagle.draborntranslate.liveaudio.AudioTranslationUpdate
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_MS
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_SIZE
import com.draborneagle.draborntranslate.liveaudio.LIVE_SAMPLE_RATE
import com.draborneagle.draborntranslate.liveaudio.MicFrame
import com.draborneagle.draborntranslate.liveaudio.MissionSpeech
import com.draborneagle.draborntranslate.liveaudio.MissionSpeechIndex
import com.draborneagle.draborntranslate.liveaudio.PortalSpeechRecognizer
import com.draborneagle.draborntranslate.liveaudio.SpokenLine
import com.draborneagle.draborntranslate.liveaudio.decibels
import com.draborneagle.draborntranslate.liveaudio.rms
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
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

    @Test fun recordedSpeechProducesTurkishSubtitlesInBothModes() {
        val mono = readFixture()
        for (mode in AudioEngine.entries) {
            val output = ArrayList<SpokenLine>()
            PortalSpeechRecognizer(context, mode == AudioEngine.GTA) { output.add(it) }.use { recognizer ->
                feed(recognizer, mono, .17f)
            }
            val line = output.firstOrNull { it.english.contains("yellow lamps", ignoreCase = true) }
                ?: error("${mode.title} did not recognize the spoken phrase: $output")
            val subtitle = translateThroughSession(mode, line.english)
            assertFalse(subtitle.fromArchive)
            assertTrue("${mode.title}: ${subtitle.turkish}",
                subtitle.turkish.contains("sarı", ignoreCase = true) && subtitle.turkish.contains("lamba", ignoreCase = true))
            assertEquals(translateThroughCamera(line.english), subtitle.turkish)
        }
    }

    @Test fun inferredPeriodDoesNotDiscardTurkishQuestion() {
        val subtitle = translateThroughSession(AudioEngine.GTA, "Why not wait near the lighthouse.")
        assertTrue(subtitle.turkish, subtitle.turkish.contains("deniz feneri") && subtitle.turkish.endsWith('?'))
    }

    private fun translateThroughSession(mode: AudioEngine, english: String): AudioSubtitle {
        val complete = CountDownLatch(1)
        var update: AudioTranslationUpdate? = null
        val engine = GameTranslatorEngine(context, mode.profile)
        val session = AudioTranslationSession(SystemClock::elapsedRealtime, { input, current, done ->
            engine.translateCaption(input, current, done, inferredPunctuation = true)
        }) {
            if (it.subtitle != null || it.failed != null) {
                update = it
                complete.countDown()
            }
        }
        try {
            if (mode == AudioEngine.GTA) session.missions = MissionSpeech(MissionSpeechIndex.load(context))
            engine.prepare {}
            instrumentation.runOnMainSync {
                val end = SystemClock.elapsedRealtime()
                session.heard(SpokenLine(english, end - 1_000L, end))
            }
            assertTrue("${mode.title} did not return a subtitle for $english", complete.await(20, TimeUnit.SECONDS))
            return requireNotNull(update?.subtitle) { "${mode.title} could not translate $english" }
        } finally {
            instrumentation.runOnMainSync { session.reset() }
            engine.close()
        }
    }

    private fun translateThroughCamera(english: String): String? {
        val complete = CountDownLatch(1)
        val engine = GameTranslatorEngine(context, GameReadingProfile.GTA_6)
        var translation: String? = null
        try {
            engine.translateCaption(TranslationInput(english), { true }, { result ->
                translation = result.text
                complete.countDown()
            })
            assertTrue("Camera pipeline did not translate $english", complete.await(20, TimeUnit.SECONDS))
            return translation
        } finally {
            engine.close()
        }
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
