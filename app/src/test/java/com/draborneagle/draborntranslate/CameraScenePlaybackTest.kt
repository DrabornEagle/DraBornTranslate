// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import com.draborneagle.draborntranslate.camera.CameraCaption
import com.draborneagle.draborntranslate.camera.CameraScene
import com.draborneagle.draborntranslate.camera.CameraSceneIdentity
import com.draborneagle.draborntranslate.camera.CameraSceneIndex
import com.draborneagle.draborntranslate.camera.CameraSceneLine
import com.draborneagle.draborntranslate.camera.CameraScenePlayback
import com.gametranslator.gametranslator_mobile.core.PackKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraScenePlaybackTest {
    private val anchor = "Keep the blue van behind the truck."
    private val next = "Wait at the corner for my signal."
    private val last = "The road is clear on this side."
    private val driving = CameraSceneIdentity("test-drive", "in-the-van", "Deneme görevi", "Araçta konuşma", false)

    @Test
    fun confirmedOcrStartsAtTheMatchedCueAndTimesTheRestWithoutFrames() {
        val scene = CameraScene.from(driving, listOf(
            line("I'll take the first turn.", "İlk dönüşten döneceğim.", 0, 1400),
            line(anchor, "Minibüsü kamyonun arkasında tut.", 2400, 3900),
            line(next, "Köşede işaretimi bekle.", 4600, 6200),
        ))
        val player = CameraScenePlayback(CameraSceneIndex(listOf(scene)), allowEstimate = false)
        assertFalse(player.observe("Mina: ${anchor.uppercase()}", 10000))
        assertTrue(player.observe("Mina: $anchor", 10170))
        assertSame(scene, player.sceneAt(10200))
        assertEquals(CameraCaption("Minibüsü kamyonun arkasında tut.", "Mina: ${anchor.uppercase()}"),
            player.frame(10200)?.caption)
        assertNull(player.frame(11500)?.caption)
        assertEquals("Köşede işaretimi bekle.", player.frame(12200)?.caption?.turkish)
        assertNull(player.frame(13800))
    }

    @Test
    fun newOcrCueReanchorsWithoutMovingToAnotherSceneAtTheEnd() {
        val scene = measuredScene(driving)
        val other = measuredScene(driving.copy(missionId = "next-mission"))
        val player = CameraScenePlayback(CameraSceneIndex(listOf(scene, other)), allowEstimate = false)
        // The same lines occur in both missions. Matching them in order still leaves two possibilities.
        assertFalse(confirm(player, anchor, 10000))
        assertFalse(confirm(player, next, 13000))
        assertNull(player.frame(13200))

        val playing = CameraScenePlayback(CameraSceneIndex(listOf(scene)), allowEstimate = false)
        assertTrue(confirm(playing, anchor, 10000))
        assertTrue(confirm(playing, next, 11800))
        assertEquals("İşaretimi bekle.", playing.frame(12000)?.caption?.turkish)
        assertEquals("Bu taraf temiz.", playing.frame(13600)?.caption?.turkish)
        assertNull(playing.frame(17000))
    }

    @Test
    fun gameplayCanBeIdentifiedWithoutAdvancingUntimedDialogue() {
        val scene = CameraScene.from(driving, listOf(line(anchor, "Aracın arkasında kal."), line(next, "İşaretimi bekle.")))
        val player = CameraScenePlayback(CameraSceneIndex(listOf(scene)), allowEstimate = true)
        assertTrue(confirm(player, anchor, 10000))
        assertEquals(driving, player.sceneAt(10200)?.identity)
        assertTrue(player.sceneAt(10200)?.estimated == true)
        assertNull(player.frame(10200))
    }

    @Test
    fun estimatedPlaybackIsOptInAndLimitedToCinematics() {
        val cinematic = driving.copy(sceneId = "intro", cinematic = true)
        val scene = CameraScene.from(cinematic, listOf(line(anchor, "Aracın arkasında kal."), line(next, "İşaretimi bekle.")))
        val index = CameraSceneIndex(listOf(scene))
        val precise = CameraScenePlayback(index, allowEstimate = false)
        assertTrue(confirm(precise, anchor, 10000))
        assertNull(precise.frame(10200))
        val estimating = CameraScenePlayback(index, allowEstimate = true)
        assertTrue(confirm(estimating, anchor, 10000))
        val first = checkNotNull(estimating.frame(10200))
        assertTrue(first.scene.estimated)
        assertEquals("İşaretimi bekle.", estimating.frame(10000 + scene.cues[1].startMs)?.caption?.turkish)
    }

    @Test
    fun commonPhraseNeedsADistinctiveFollowUpAndStoppingSuppressesTheCurrentScene() {
        val first = measuredScene(driving)
        val second = CameraScene.from(driving.copy(sceneId = "on-foot"), listOf(
            line(anchor, "Burada bekle.", 0, 1500),
            line("I'll circle the loading dock.", "Yükleme alanının etrafından dolaşacağım.", 2200, 3400),
        ))
        val player = CameraScenePlayback(CameraSceneIndex(listOf(first, second)), allowEstimate = false)
        assertFalse(confirm(player, anchor, 10000))
        assertTrue(confirm(player, next, 13000))
        assertSame(first, player.frame(13200)?.scene)
        player.stop()
        assertNull(player.frame(13900))
        assertTrue(confirm(player, next, 14000))
        assertNull(player.frame(14200))
    }

    @Test
    fun registeredSpeakerLinesCanOverlapWithoutLosingEitherEndTime() {
        val timed = CameraScene.from(driving, listOf(
            line(anchor, "Mina: Aracın arkasında kal.", 0, 4400),
            line(next, "Ece: İşaretimi bekle.", 2000, 3300),
            line(last, "Mina: Bu taraf temiz.", 4800, 6100),
        ))
        val player = CameraScenePlayback(CameraSceneIndex(listOf(timed)), allowEstimate = false)
        assertTrue(confirm(player, anchor, 10000))
        assertEquals("Mina: Aracın arkasında kal.\nEce: İşaretimi bekle.", player.frame(12500)?.caption?.turkish)
        assertEquals("Mina: Aracın arkasında kal.", player.frame(13700)?.caption?.turkish)
        assertNull(player.frame(14400)?.caption)
        assertEquals("Mina: Bu taraf temiz.", player.frame(14800)?.caption?.turkish)
    }

    @Test
    fun visibleHeldCueCanDelayAnEstimateAndArchivedGameplayCanStopIt() {
        val cinematic = driving.copy(sceneId = "intro", cinematic = true)
        val scene = CameraScene.from(cinematic, listOf(line(anchor, "Aracın arkasında kal."), line(next, "İşaretimi bekle.")))
        val conflicting = PackKey.keyNumber(last)!!
        val player = CameraScenePlayback(CameraSceneIndex(listOf(scene), setOf(conflicting)), allowEstimate = true)
        assertTrue(confirm(player, anchor, 10000))
        val firstEnd = 10000 + scene.cues[0].endMs
        var at = 10300L
        while (at < firstEnd) {
            player.observe(anchor, at)
            at += 200L
        }
        assertEquals("Aracın arkasında kal.", player.frame(firstEnd)?.caption?.turkish)
        assertTrue(confirm(player, last, firstEnd + 200))
        assertNull(player.frame(firstEnd + 400))
    }

    private fun measuredScene(identity: CameraSceneIdentity) = CameraScene.from(identity, listOf(
        line(anchor, "Aracın arkasında kal.", 0, 1400),
        line(next, "İşaretimi bekle.", 2200, 3500),
        line(last, "Bu taraf temiz.", 4000, 5200),
    ))

    private fun confirm(player: CameraScenePlayback, text: String, at: Long): Boolean {
        assertFalse(player.observe(text, at))
        return player.observe(text, at + 160L)
    }

    private fun line(en: String, tr: String, start: Long? = null, end: Long? = null) =
        CameraSceneLine(PackKey.keyNumber(en), CameraCaption(tr, ""), start, end)
}
