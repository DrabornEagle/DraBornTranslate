// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import com.draborneagle.draborntranslate.camera.CameraCaption
import com.draborneagle.draborntranslate.camera.CameraScene
import com.draborneagle.draborntranslate.camera.CameraSceneIdentity
import com.draborneagle.draborntranslate.camera.CameraSceneIndex
import com.draborneagle.draborntranslate.camera.CameraSceneLine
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

    @Test fun newestSubtitleCancelsOldInferenceAndReceivesRecentDialogue() {
        var clock = 2_500L
        val submitted = ArrayList<Triple<TranslationInput, () -> Boolean, (TranslationReply) -> Unit>>()
        val outputs = ArrayList<AudioTranslationUpdate>()
        val session = AudioTranslationSession({ clock }, { input, current, done ->
            submitted.add(Triple(input, current, done))
        }, { outputs.add(it) })
        session.heard(SpokenLine("Can you drive?", 500, 2_050))
        clock = 3_700L
        session.heard(SpokenLine("I can.", 2_800, 3_350))
        assertFalse(submitted.first().second())
        assertEquals("Can you drive?", submitted.last().first.previousSubtitle)
        submitted.first().third(TranslationReply("Sürebilir misin?"))
        assertNull(outputs.last().subtitle)
        submitted.last().third(TranslationReply("Sürebilirim."))
        assertEquals("Sürebilirim.", outputs.last().subtitle?.turkish)
        assertEquals(350L, outputs.last().subtitle?.latencyMs)
        session.reset()
        assertFalse(submitted.last().second())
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
