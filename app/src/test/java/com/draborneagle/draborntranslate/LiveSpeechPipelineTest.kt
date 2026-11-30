// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import com.draborneagle.draborntranslate.liveaudio.ContextTranslation
import com.draborneagle.draborntranslate.liveaudio.DialoguePrompt
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_MS
import com.draborneagle.draborntranslate.liveaudio.LIVE_FRAME_SIZE
import com.draborneagle.draborntranslate.liveaudio.LiveMode
import com.draborneagle.draborntranslate.liveaudio.MicFrame
import com.draborneagle.draborntranslate.liveaudio.VoiceSegment
import com.draborneagle.draborntranslate.liveaudio.VoiceSegments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSpeechPipelineTest {
    @Test fun quietShortSpeechKeepsItsLeadAndClosesAtThePause() {
        val output = mutableListOf<VoiceSegment>()
        val segmenter = VoiceSegments(LiveMode.BALANCED, output::add)
        fun push(index: Int, voice: Float) {
            val time = 1000L + index * LIVE_FRAME_MS
            segmenter.push(MicFrame(FloatArray(LIVE_FRAME_SIZE) { index / 100f }, time, 1, index.toLong(), -36f, false),
                voice, time + LIVE_FRAME_MS)
        }
        for (i in 0..11) push(i, .08f)
        push(12, .37f)
        push(13, .46f)
        push(14, .33f)
        for (i in 15..27) push(i, .06f)
        val segment = output.single()
        assertEquals(1000 + 12 * LIVE_FRAME_MS, segment.startMs)
        assertEquals(1000 + 15 * LIVE_FRAME_MS, segment.endMs)
        assertTrue(segment.samples.size > 10 * LIVE_FRAME_SIZE)
        assertEquals(3, segment.voicedFrames)
        assertFalse(segment.cutOff)
    }

    @Test fun anIsolatedBurstDoesNotBecomeAnUtterance() {
        val output = mutableListOf<VoiceSegment>()
        val segmenter = VoiceSegments(LiveMode.BALANCED, output::add)
        for (i in 0..20) {
            val time = 1000L + i * LIVE_FRAME_MS
            segmenter.push(MicFrame(FloatArray(LIVE_FRAME_SIZE), time, 1, i.toLong(), -18f, false),
                if (i == 5) .8f else .04f, time + LIVE_FRAME_MS)
        }
        assertTrue(output.isEmpty())
    }

    @Test fun heatMeansDifferentThingsInAChaseAndInAHotCar() {
        val chase = ContextTranslation(LiveMode.BALANCED) { _, _ -> null }
        chase.remember("A police cruiser spotted our car.", 1000)
        assertEquals("Polis peşimize düştü.", chase.translate("We got heat on us.", null, 1600))

        val weather = ContextTranslation(LiveMode.BALANCED) { _, _ -> null }
        weather.remember("The AC just died. It's ninety-five in the shade.", 1000)
        assertEquals("Sıcak bastırdı.", weather.translate("We got heat on us.", null, 1600))
    }

    @Test fun contextualTranslationUsesOnlyRelevantRecentDialogue() {
        var request: Pair<String, String?>? = null
        val translation = ContextTranslation(LiveMode.BALANCED, contextual = { source, background ->
            request = source to background
            "Öteki kapıyı kullan."
        }) { _, _ -> null }
        translation.remember("We're going to the beach.", 100)
        translation.remember("That door is locked.", 9100)
        assertEquals("Öteki kapıyı kullan.", translation.translate("Use the other one.", null, 10100))
        assertEquals("Use the other one." to "That door is locked.", request)
        assertEquals("Hy-MT2", translation.activeEngine)
    }

    @Test fun contextualModelCannotReturnItsPrompt() {
        assertNull(DialoguePrompt.subtitle("[Source Text]\nOpen the door.", "Open the door.", null))
        assertNull(DialoguePrompt.subtitle("[Arka Plan Bilgisi] Bir kapı var.", "Open the door.", null))
        assertNull(DialoguePrompt.subtitle("Take the first exit.", "Open the door.", "Take the first exit."))
    }
}
