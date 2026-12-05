// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import com.draborneagle.draborntranslate.camera.CameraCaption
import com.draborneagle.draborntranslate.camera.CameraScene
import com.draborneagle.draborntranslate.camera.CameraSceneIdentity
import com.draborneagle.draborntranslate.camera.CameraSceneIndex
import com.draborneagle.draborntranslate.camera.CameraSceneLine
import com.draborneagle.draborntranslate.camera.captionTranslationMatches
import com.draborneagle.draborntranslate.liveaudio.AudioTranslationSession
import com.draborneagle.draborntranslate.liveaudio.AudioTranslationUpdate
import com.draborneagle.draborntranslate.liveaudio.LiveLanguage
import com.draborneagle.draborntranslate.liveaudio.LiveMeaning
import com.draborneagle.draborntranslate.liveaudio.MissionSpeech
import com.draborneagle.draborntranslate.liveaudio.MissionSpeechIndex
import com.draborneagle.draborntranslate.liveaudio.PortalSpeechRecognizer
import com.draborneagle.draborntranslate.liveaudio.SpokenLine
import com.gametranslator.gametranslator_mobile.core.PackKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAudioRegressionTest {
    @Test fun hashedDialogueFindsAMissionDespiteDifferentContractions() {
        val first = 451L
        val second = 452L
        val scene = scene("harbor", "Limana dönüş",
            first to "Rey: Bu gece eski limana geri döneceğiz.",
            second to "Rey: Fenerin yanında bekle.")
        val fingerprints = mapOf(
            first to words("We're going back to the old harbor tonight."),
            second to words("Wait by the lighthouse."),
        )
        val tracker = MissionSpeech(MissionSpeechIndex(CameraSceneIndex(listOf(scene)), fingerprints))
        val match = tracker.observe("Um, we are going back to the old harbor tonight.", 4_000L)
        assertEquals("Limana dönüş", match?.identity?.missionName)
        assertEquals("Rey: Bu gece eski limana geri döneceğiz.", match?.turkish)
        assertEquals("Rey: Fenerin yanında bekle.", tracker.observe("Wait by the lighthouse.", 5_000L)?.turkish)
        assertNull(tracker.observe("There is a party across town.", 7_000L))
        assertNull(tracker.active(41_000L))
    }

    @Test fun sharedLinesNeedASecondDistinctClue() {
        val shared = requireNotNull(PackKey.keyNumber("We can leave the old ferry after midnight."))
        val first = requireNotNull(PackKey.keyNumber("Look for the blue cabin across the river."))
        val second = requireNotNull(PackKey.keyNumber("The door is already open."))
        val scenes = listOf(
            scene("north", "Kuzey", shared to "Eski feribottan gece yarısından sonra ayrılabiliriz.",
                first to "Nehrin karşısındaki mavi kulübeyi ara."),
            scene("south", "Güney", shared to "Eski feribottan gece yarısından sonra ayrılabiliriz.",
                second to "Kapı zaten açık."),
        )
        val tracker = MissionSpeech(MissionSpeechIndex(CameraSceneIndex(scenes), emptyMap()))
        assertNull(tracker.observe("We can leave the old ferry after midnight.", 4_000))
        assertNull(tracker.active(4_200))
        assertEquals("Güney", tracker.observe("The door is already open.", 5_000)?.identity?.missionName)
    }

    @Test fun continuousSpeechFinishesInferenceAndKeepsOnlyTheLatestWaitingLine() {
        var clock = 2_500L
        val submitted = ArrayList<Triple<TranslationInput, () -> Boolean, (TranslationReply) -> Unit>>()
        val outputs = ArrayList<AudioTranslationUpdate>()
        val session = AudioTranslationSession({ clock }, { input, current, done ->
            submitted.add(Triple(input, current, done))
        }, { outputs.add(it) })
        session.heard(SpokenLine("Can you drive?", 500, 2_050))
        clock = 3_100L
        session.heard(SpokenLine("Do you have the keys?", 2_150, 2_880))
        clock = 3_680L
        session.heard(SpokenLine("I do.", 2_960, 3_380))
        assertTrue(submitted.single().second())
        submitted.first().third(TranslationReply("Sürebilir misin?"))
        assertEquals("Sürebilir misin?", outputs[1].subtitle?.turkish)
        assertEquals("I do.", submitted.last().first.text)
        assertEquals("Do you have the keys?", submitted.last().first.previousSubtitle)
        submitted.last().third(TranslationReply("Bende."))
        assertEquals("Bende.", outputs.last().subtitle?.turkish)
        assertEquals(300L, outputs.last().subtitle?.latencyMs)
        session.reset()
        assertFalse(submitted.last().second())
    }

    @Test fun fallingBehindSkipsOneOldCueWithoutStarvingTheNext() {
        var clock = 2_200L
        val submitted = ArrayList<Triple<TranslationInput, () -> Boolean, (TranslationReply) -> Unit>>()
        val outputs = ArrayList<AudioTranslationUpdate>()
        val session = AudioTranslationSession({ clock }, { input, current, done ->
            submitted.add(Triple(input, current, done))
        }, { outputs.add(it) })
        session.heard(SpokenLine("Can you drive?", 500, 2_050))
        clock = 4_000L
        session.heard(SpokenLine("Do you have the keys?", 2_800, 3_350))
        assertFalse(submitted.single().second())
        submitted.first().third(TranslationReply("Sürebilir misin?"))
        assertNull(outputs[1].subtitle)
        assertEquals("Do you have the keys?", submitted.last().first.text)

        clock = 5_500L
        session.heard(SpokenLine("I do.", 4_400, 4_800))
        assertTrue(submitted.last().second())
        submitted.last().third(TranslationReply("Anahtarlar sende mi?"))
        assertEquals("Anahtarlar sende mi?", outputs[2].subtitle?.turkish)
        assertEquals("Do you have the keys?", submitted.last().first.previousSubtitle)
    }

    @Test fun obviouslyBrokenSpeechNeedsIndependentCorroboration() {
        val broken = "Good good good because as you are about to leave the ink is dry with a all the wheels are."
        assertTrue(LiveLanguage.needsSpeechReview(broken))
        assertNull(LiveLanguage.corroboratedSpeech(broken, broken))
        assertNull(LiveLanguage.corroboratedSpeech(broken, "The yellow lamps light up."))

        val source = "Leave a all the spare keys by the door."
        val corrected = "Leave all the spare keys by the door."
        assertEquals(corrected, LiveLanguage.corroboratedSpeech(source, corrected))
        assertFalse(LiveLanguage.needsSpeechReview("No, no, no. The keys are over there."))
    }

    @Test fun aNewerArchiveSubtitleCancelsPendingInference() {
        val source = "Take the next ferry after sunrise."
        val key = requireNotNull(PackKey.keyNumber(source))
        val archive = scene("ferry", "Feribot", key to "Güneş doğunca bir sonraki feribota bin.")
        val outputs = ArrayList<AudioTranslationUpdate>()
        lateinit var deliver: (TranslationReply) -> Unit
        lateinit var current: () -> Boolean
        val session = AudioTranslationSession({ 3_000L }, { _, active, done ->
            current = active
            deliver = done
        }, { outputs.add(it) })
        session.missions = MissionSpeech(MissionSpeechIndex(CameraSceneIndex(listOf(archive)), emptyMap()))
        session.heard(SpokenLine("We arrived early.", 500L, 1_400L))
        session.heard(SpokenLine(source, 1_700L, 2_700L))
        assertFalse(current())
        deliver(TranslationReply("Erken geldik."))
        assertEquals(2, outputs.size)
        assertEquals("Güneş doğunca bir sonraki feribota bin.", outputs.last().subtitle?.turkish)
    }

    @Test fun syntheticPunctuationDoesNotInvalidateSpokenQuestions() {
        val source = "Why not wait near the lighthouse."
        val turkish = "Neden deniz fenerinin yakınında beklemiyoruz?"
        assertTrue(captionTranslationMatches(source, turkish, verifyQuestion = false))
        assertFalse(captionTranslationMatches(source, turkish, verifyQuestion = true))
        assertFalse(captionTranslationMatches("Don't turn left.", "Sağa dön.", verifyQuestion = false))
    }

    @Test fun archivedSubtitleSkipsInference() {
        val source = "Take the next ferry after sunrise."
        val key = requireNotNull(PackKey.keyNumber(source))
        val archive = scene("ferry", "Feribot", key to "Güneş doğunca bir sonraki feribota bin.")
        val subtitles = ArrayList<AudioTranslationUpdate>()
        val session = AudioTranslationSession({ 2_100L }, { _, _, _ -> error("Unexpected inference") },
            { subtitles.add(it) })
        session.missions = MissionSpeech(MissionSpeechIndex(CameraSceneIndex(listOf(archive)), emptyMap()))
        session.heard(SpokenLine(source, 600, 1_700))
        assertTrue(subtitles.single().subtitle?.fromArchive == true)
        assertEquals("Feribot", subtitles.single().mission?.missionName)
    }

    @Test fun punctuationPreservesExplicitQuestions() {
        assertEquals("Did you see the ferry?", PortalSpeechRecognizer.punctuate("Did you see the ferry"))
        assertEquals("I saw the ferry.", PortalSpeechRecognizer.punctuate("I saw the ferry"))
        assertEquals("Why not wait a minute?", PortalSpeechRecognizer.punctuate("Why not wait a minute"))
    }

    private fun words(text: String) = LiveLanguage.tokenKeys(LiveLanguage.matchingKey(text))
    private fun scene(id: String, title: String, vararg lines: Pair<Long, String>) =
        CameraScene.from(CameraSceneIdentity(id, "start", title, "İskele", false),
            lines.map { (key, tr) -> CameraSceneLine(key, CameraCaption(tr, "")) })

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
