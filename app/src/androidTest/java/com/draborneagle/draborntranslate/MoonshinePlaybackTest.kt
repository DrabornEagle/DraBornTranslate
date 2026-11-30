// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_MS
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_SIZE
import com.draborneagle.draborntranslate.liveaudio.LiveModels
import com.draborneagle.draborntranslate.liveaudio.LiveMtNative
import com.draborneagle.draborntranslate.liveaudio.LiveSettings
import com.draborneagle.draborntranslate.liveaudio.MicFrame
import com.draborneagle.draborntranslate.liveaudio.MoonshineSpeech
import com.draborneagle.draborntranslate.liveaudio.SpeechPhrase
import com.draborneagle.draborntranslate.liveaudio.decibels
import com.draborneagle.draborntranslate.liveaudio.rms
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MoonshinePlaybackTest {
    @Test fun quietSpeechProducesEnglishThroughTheBundledModel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.assets.open("live-audio/moonshine-spoken.wav").use { it.readBytes() }
        val mono = decodeWave(fixture)
        val model = LiveModels.catalog(context).single { it.id == "moonshine-base" }
        assertTrue(LiveModels.available(context, model))
        val error = AtomicReference<String>()
        val phrases = LinkedBlockingQueue<SpeechPhrase>()
        val start = SystemClock.elapsedRealtime()
        val count = mono.size / LIVE_FRAME_SIZE + 40
        MoonshineSpeech(context, model, LiveSettings(context).options(), { phrases.add(it) },
            {}, {}, { error.set(it) }).use { speech ->
            for (index in 0 until count) {
                val samples = FloatArray(LIVE_FRAME_SIZE) { offset ->
                    val time = index * LIVE_FRAME_SIZE + offset - 12 * LIVE_FRAME_SIZE
                    val noise = (.001 * sin(time * 2 * PI * 105 / 16_000)).toFloat()
                    noise + (mono.getOrNull(time) ?: 0f) * .17f
                }
                speech.push(MicFrame(samples, start + index * LIVE_FRAME_MS, 1, index.toLong(),
                    decibels(rms(samples)), false), 0)
            }
            val first = phrases.poll(15, TimeUnit.SECONDS)
            assertNull(error.get())
            assertTrue("First recognized phrase: ${first?.text}", first?.text?.contains("your country", ignoreCase = true) == true)
        }
    }

    @Test fun bundledNativeTranslationBridgeLoads() {
        assertTrue(LiveMtNative.supported)
    }

    private fun decodeWave(bytes: ByteArray): FloatArray {
        val reader = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val sampleRate = reader.getInt(24)
        val channels = reader.getShort(22).toInt()
        check(channels == 1 && reader.getShort(34).toInt() == 16)
        var offset = 12
        while (reader.getInt(offset) != 0x61746164) {
            val size = reader.getInt(offset + 4)
            offset += 8 + size + (size % 2)
        }
        val count = reader.getInt(offset + 4) / 2
        val data = offset + 8
        return FloatArray(count * 16_000 / sampleRate) { i ->
            val position = i.toLong() * sampleRate
            val left = (position / 16_000).toInt()
            val fraction = (position % 16_000) / 16_000f
            val a = reader.getShort(data + left * 2) / 32768f
            val b = reader.getShort(data + minOf(left + 1, count - 1) * 2) / 32768f
            a + (b - a) * fraction
        }
    }
}
