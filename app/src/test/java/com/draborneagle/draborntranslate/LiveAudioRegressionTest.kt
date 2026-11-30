// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import com.draborneagle.draborntranslate.liveaudio.ContextTranslation
import com.draborneagle.draborntranslate.liveaudio.DialogueEvidence
import com.draborneagle.draborntranslate.liveaudio.LiveLanguage
import com.draborneagle.draborntranslate.liveaudio.LiveMeaning
import com.draborneagle.draborntranslate.liveaudio.LiveMode
import com.draborneagle.draborntranslate.liveaudio.SpokenUtterances
import com.draborneagle.draborntranslate.liveaudio.SpeechEvidence
import com.draborneagle.draborntranslate.liveaudio.liveCaptionReadingMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAudioRegressionTest {
    @Test fun lowLevelSpeechCanOpenAndSustainAStream() {
        assertTrue(SpeechEvidence.audible(.35f, -54f, -61f, continuing = false))
        assertTrue(SpeechEvidence.audible(.24f, -53f, -60f, continuing = true))
        assertFalse(SpeechEvidence.audible(.18f, -44f, -45f, continuing = false))
        assertFalse(SpeechEvidence.audible(.52f, -80f, -84f, continuing = false))
    }

    @Test fun aSoftSentenceCanPassWithoutTaggingAMission() {
        assertTrue(SpeechEvidence.recognized("We gotta go", .49f, 8, 0, .53f))
        assertFalse(SpeechEvidence.mayUpdateMission(.49f, 0, .53f))
    }

    @Test fun shortSpeechSurvivesWhileWeakNoiseDoesNotBecomeAWord() {
        assertTrue(SpeechEvidence.recognized("Wait", .64f, 3, 0, .53f))
        assertFalse(SpeechEvidence.recognized("Wait", .40f, 7, 0, .43f))
        assertNull(LiveLanguage.clean("[Music]"))
    }

    @Test fun slangAndMissingApostrophesRetainMeaning() {
        val engine = ContextTranslation(LiveMode.BALANCED) { _, _ -> error("Expected a direct dialogue match") }
        val english = requireNotNull(LiveLanguage.clean("DON T BULLSHIT ME"))
        assertEquals("Don't bullshit me", english)
        assertEquals("Bana palavra sıkma.", engine.translate(english, null, 0L))
        assertEquals("İyi misin?", engine.translate("You good", null, 0L))
        assertEquals("Gaza bas!", engine.translate("Floor it", null, 0L))
        assertEquals("Arkamı kollayacaksın, değil mi?", engine.translate("You got my back", null, 0L))
        assertEquals("Bunun için başımızı belaya sokmaya değmez.",
            engine.translate(requireNotNull(LiveLanguage.clean("THIS AINT WORTH THE TROUBLE")), null, 0L))
    }

    @Test fun pursuitContextExpiresBeforeAnUnrelatedScene() {
        val engine = ContextTranslation(LiveMode.BALANCED) { _, _ -> error("Expected a direct dialogue match") }
        engine.remember("The cops are closing in.", 2000L)
        assertEquals("Polis peşimize düştü.", engine.translate("We got heat on us", null, 2500L))
        assertEquals("Peşimizdeler.", engine.translate("We got heat on us", null, 20_000L))
    }

    @Test fun ambiguousGamePhrasesAreClarifiedBeforeInference() {
        val inputs = mutableListOf<String>()
        val engine = ContextTranslation(LiveMode.BALANCED) { text, _ -> inputs.add(text); "Çeviri." }
        engine.translate("They charged me 500 bucks, not 50.", null, 0L)
        engine.translate("Can we still cut through the back alley?", null, 1000L)
        engine.translate("The guard is on his way.", "Cezaevi", 2000L)
        assertTrue(inputs[0].contains("made me pay 500"))
        assertTrue(inputs[0].contains("not 50"))
        assertTrue(inputs[1].contains("go through the back alley"))
        assertFalse(inputs[2].contains("security guard"))
    }

    @Test fun balancedUsesTheQualityDecoderAndNormalLinesReuseTheCache() {
        val widths = mutableListOf<Int>()
        val engine = ContextTranslation(LiveMode.BALANCED) { _, width ->
            widths.add(width)
            "Otoparkın yanında dur."
        }
        assertEquals("Otoparkın yanında dur.", engine.translate("Stop beside the parking lot", null, 0L))
        engine.remember("I am already here.", 1000L)
        engine.translate("Stop beside the parking lot", null, 2000L)
        engine.translate("Stop beside the parking lot", null, 3000L)
        assertEquals(listOf(3), widths)
        assertTrue(liveCaptionReadingMs(8) < liveCaptionReadingMs(50))
    }

    @Test fun aNearArchiveMatchCannotSwapTheActionOrItsDirection() {
        fun words(s: String) = LiveLanguage.tokenKeys(LiveLanguage.matchingKey(s))
        val original = words("Wait for Raul at the corner then turn left when you see the truck")
        assertTrue(DialogueEvidence.sameArchiveWords(original,
            words("Wait for Raul at the corner um then turn left when you see the truck")))
        assertFalse(DialogueEvidence.sameArchiveWords(original,
            words("Wait for Raul at the corner then turn right when you see the truck")))
        assertFalse(DialogueEvidence.sameArchiveWords(original,
            words("Wait for Jason at the corner then turn left when you see the truck")))
        assertFalse(DialogueEvidence.sameArchiveWords(original,
            words("Wait for Raul at the corner then don't turn left when you see the truck")))
    }

    @Test fun aCutCommandWaitsForItsObject() {
        val words = SpokenUtterances()
        assertNull(words.accept("Don't go through the", 1000L, 2200L, overlaps = false, cut = true))
        val joined = checkNotNull(words.accept("Through the front door", 2250L, 3010L, overlaps = true, cut = false))
        assertEquals("Don't go through the front door", joined.text)
        assertEquals(1000L, joined.startMs)
        assertTrue(joined.joined)
        assertTrue(DialogueEvidence.brokenStart("T in the car", "T"))
        assertFalse(DialogueEvidence.brokenStart("B team is ready", " B"))
    }

    @Test fun aStaleIncompleteSentenceNeverUsesTheNextSpeaker() {
        val words = SpokenUtterances()
        assertNull(words.accept("I want the", 0L, 1200L, overlaps = false, cut = false))
        words.expire(3100L, speaking = false)
        assertEquals(1, words.takeRejected())
        val next = checkNotNull(words.accept("Stay here", 3900L, 4450L, overlaps = false, cut = false))
        assertEquals("Stay here", next.text)
        assertFalse(next.joined)
    }

    @Test fun punctuationRestorationCannotInventRecognizedWords() {
        val sent = mutableListOf<String>()
        val engine = ContextTranslation(LiveMode.BALANCED, { "Give Raul the keys." }) { text, _ ->
            sent.add(text)
            "Para burada kaldı."
        }
        assertEquals("Para burada kaldı.", engine.translate("The money stayed here", null, 0L))
        assertEquals("The money stayed here.", sent.single())
    }

    @Test fun speakerContextDistinguishesDecliningADrinkAndGettingDown() {
        val refuser = ContextTranslation(LiveMode.BALANCED) { _, _ -> error("Expected a contextual translation") }
        refuser.remember("Want another beer?", 1000L)
        assertEquals("Sağ ol, gerek yok.", refuser.translate("I'm good", null, 1450L))
        refuser.remember("There's a ladder from the balcony.", 3000L)
        assertEquals("Aşağı in.", refuser.translate("Get down", null, 3450L))
        refuser.remember("They're shooting at us.", 5100L)
        assertEquals("Yere yat!", refuser.translate("Get down", null, 5700L))
    }

    @Test fun conflictingNumbersNamesDirectionsAndInstructionsAreRejected() {
        val exchange = LiveMeaning("Raul paid Jason 500 bucks, not 50.")
        assertFalse(exchange.accepts("Raul Jason'a 500 değil 500 dolar ödedi."))
        assertFalse(exchange.accepts("Raul Lucia'ya 500 dolar ödedi, 50 değil."))
        assertTrue(exchange.accepts("Raul Jason'a 500 dolar ödedi, 50 değil."))
        val movement = LiveMeaning("Don't turn left.")
        assertFalse(movement.accepts("Sola dön."))
        assertFalse(movement.accepts("Sağa dönme."))
        assertTrue(movement.accepts("Sola dönme."))
        val doubt = LiveMeaning("I don't think she's the one who sent it.")
        assertFalse(doubt.accepts("Onu gönderen o değil."))
        assertTrue(doubt.accepts("Onu gönderenin o olduğunu sanmıyorum."))
    }
}
