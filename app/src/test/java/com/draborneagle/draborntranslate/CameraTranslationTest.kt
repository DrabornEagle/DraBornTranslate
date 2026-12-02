// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import com.draborneagle.draborntranslate.camera.CameraLine
import com.draborneagle.draborntranslate.camera.CameraMode
import com.draborneagle.draborntranslate.camera.CameraSpeakers
import com.draborneagle.draborntranslate.camera.CameraOutput
import com.draborneagle.draborntranslate.camera.CameraText
import com.draborneagle.draborntranslate.camera.CameraTranslationSession
import com.draborneagle.draborntranslate.camera.cameraReadingRegion
import com.draborneagle.draborntranslate.camera.cameraHasSoftEdges
import com.draborneagle.draborntranslate.camera.cameraRegion
import com.draborneagle.draborntranslate.camera.cameraSubtitlePixels
import com.draborneagle.draborntranslate.camera.cameraText
import com.draborneagle.draborntranslate.camera.cameraTranslationMatches
import com.gametranslator.gametranslator_mobile.core.TextBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraTranslationTest {
    @Test fun `soft focus requires edges and distinguishes blurry strokes`() {
        val width = 192
        val height = 72
        val sharp = ByteArray(width * height) { if ((it % width) / 16 % 2 == 0) 45 else 205.toByte() }
        val blur = ByteArray(sharp.size) { index ->
            val x = index % width
            val row = index - x
            ((-6..6).sumOf { offset ->
                sharp[row + (x + offset).coerceIn(0, width - 1)].toInt() and 255
            } / 13).toByte()
        }
        assertFalse(cameraHasSoftEdges(ByteArray(sharp.size) { 96 }, width, height))
        assertFalse(cameraHasSoftEdges(sharp, width, height))
        assertTrue(cameraHasSoftEdges(blur, width, height))
    }

    @Test fun `soft focus does not publish half a subtitle`() {
        val region = CameraMode.SUBTITLES.defaultRegion
        val lines = listOf(
            CameraLine("Meet me at the bridge.", TextBox(.26, .73, .74, .77), 0, .86f),
            CameraLine("We have a lot to discuss.", TextBox(.24, .79, .76, .83), 0, .48f),
        )
        assertEquals("Meet me at the bridge. We have a lot to discuss.", cameraText(lines, region, CameraMode.SUBTITLES).single().source)
        assertTrue(cameraText(lines, region, CameraMode.SUBTITLES, softEdges = true).isEmpty())
    }

    @Test fun `camera corrects only single unambiguous speaker glyphs`() {
        val speakers = CameraSpeakers(listOf("Eddie Acosta", "Freddie", "Cal Hampton"))
        assertEquals("Eddie: Meet me at the bridge.", speakers.repair("Edoie: Meet me at the bridge."))
        assertEquals("Freddie: I'm here.", speakers.repair("Freddie: I'm here."))
        assertEquals("Edwie: I'm here.", speakers.repair("Edwie: I'm here."))
        assertEquals("Edoie and me.", speakers.repair("Edoie and me."))
    }

    private val box = TextBox(.25, .78, .75, .82)

    @Test fun `subtitle area joins a wrapped line and ignores HUD noise`() {
        val lines = listOf(
            CameraLine("SELECT", TextBox(.42, .9, .57, .94), 0, .98f),
            CameraLine("Jason: Don't turn", box, 1, .91f),
            CameraLine("left at the bridge.", TextBox(.32, .83, .68, .87), 1, .88f),
            CameraLine("Pause menu", TextBox(.06, .05, .3, .1), 2, .98f),
            CameraLine("random letters?", TextBox(.2, .88, .8, .92), 3, .31f),
        )
        val result = cameraText(lines, CameraMode.SUBTITLES.defaultRegion, CameraMode.SUBTITLES).single()
        assertEquals("Jason: Don't turn left at the bridge.", result.source)
        assertEquals(TextBox(.25, .78, .75, .87), result.box)
    }

    @Test fun `screen area keeps separate text blocks, including short controls`() {
        val lines = listOf(
            CameraLine("GOAL", TextBox(.12, .10, .30, .15), 0, .96f),
            CameraLine("Meet Lucia at the pier", TextBox(.1, .16, .4, .20), 0, .96f),
            CameraLine("BACK", TextBox(.70, .80, .88, .85), 1, .90f),
            CameraLine("Outside the camera region", TextBox(.21, .97, .83, 1.0), 2, .99f),
        )
        val result = cameraText(lines, CameraMode.SCREEN.defaultRegion, CameraMode.SCREEN)
        assertEquals(listOf("GOAL Meet Lucia at the pier", "BACK"), result.map { it.source })
    }

    @Test fun `area selection accepts reverse drags and rejects taps`() {
        assertEquals(TextBox(0.0, .30, .80, 1.0), cameraRegion(.80, 1.1, -.03, .30))
        assertNull(cameraRegion(.35, .35, .37, .37))
    }

    @Test fun `a fitted preview keeps the reading area inside the image`() {
        val image = TextBox(.0, .16, 1.0, .81)
        val beneathImage = TextBox(.15, .86, .85, .99)
        val defaultBand = cameraReadingRegion(image, CameraMode.SUBTITLES, beneathImage)
        assertEquals(.55, defaultBand.top, .000001)
        assertTrue(defaultBand.bottom < image.bottom)

        val overlapping = TextBox(.14, .72, .94, .91)
        assertEquals(TextBox(.14, .72, .94, .81), cameraReadingRegion(image, CameraMode.SUBTITLES, overlapping))
    }

    @Test fun `a wider scan recovers soft subtitles above the automatic band`() {
        val image = TextBox(.1, .0, .9, 1.0)
        val region = cameraReadingRegion(image, CameraMode.SUBTITLES, null)
        val wider = cameraReadingRegion(image, CameraMode.SUBTITLES, null, widerSubtitles = true)
        val lines = listOf(CameraLine("I'll be there in a minute.", TextBox(.25, .51, .75, .55), 0, .58f))
        assertTrue(cameraText(lines, region, CameraMode.SUBTITLES, softEdges = true).isEmpty())
        assertEquals(lines.single().text, cameraText(lines, wider, CameraMode.SUBTITLES, softEdges = true).single().source)
        assertEquals(region, cameraReadingRegion(image, CameraMode.SUBTITLES, region, widerSubtitles = true))
    }

    @Test fun `subtitle strokes remain separate on a bright camera crop`() {
        val luma = ByteArray(32 * 12) { 180.toByte() }
        for (y in 3..8) for (x in 12..15) luma[y * 32 + x] = 209.toByte()
        val prepared = cameraSubtitlePixels(luma, 32, 12)
        val stroke = prepared[4 * 32 + 13] and 255
        val background = prepared[4 * 32 + 7] and 255
        assertTrue(stroke - background >= 100)
        assertEquals(luma.size, prepared.size)
    }

    @Test fun `late replies cannot replace the next subtitle and the next request has context`() {
        val pending = mutableListOf<Request>()
        var screen = CameraOutput()
        var time = 1000L
        val camera = CameraTranslationSession({ time }, { input, current, done -> pending.add(Request(input, current, done)) }) {
            screen = it
        }
        val first = CameraText("Who has the keys?", box)
        val second = CameraText("I do.", box)
        camera.read(listOf(first))
        assertTrue(pending.isEmpty())
        time += 170
        camera.read(listOf(first))
        val stale = pending.single()
        assertTrue(stale.current())
        time += 170
        camera.read(listOf(second))
        time += 170
        camera.read(listOf(second))
        assertFalse(stale.current())
        stale.done(TranslationReply("Anahtarlar kimde?"))
        assertTrue(screen.showing.isEmpty())
        val next = pending.last()
        assertEquals("Who has the keys?", next.input.previousSubtitle)
        next.done(TranslationReply("Bende."))
        assertEquals("Bende.", screen.showing.single().turkish)
        camera.read(emptyList())
        time += 640
        camera.read(emptyList())
        assertTrue(screen.showing.isEmpty())
    }

    @Test fun `a brief OCR miss between two subtitle readings still allows translation`() {
        var time = 1000L
        val pending = mutableListOf<Request>()
        val camera = CameraTranslationSession({ time }, { input, current, done -> pending.add(Request(input, current, done)) }) {}
        val line = CameraText("Meet me outside.", box)
        camera.read(listOf(line))
        time += 140
        camera.read(emptyList())
        assertTrue(pending.isEmpty())
        time += 140
        camera.read(listOf(line))
        assertEquals(line.source, pending.single().input.text)
    }

    @Test fun `the semantic check protects direction destination question and negation`() {
        assertTrue(cameraTranslationMatches("Turn right at dock 12, Lucia.", "12 numaralı iskelede sağa dön, Lucia."))
        assertFalse(cameraTranslationMatches("Turn right at dock 12, Lucia.", "12 numaralı iskelede sola dön, Lucia."))
        assertFalse(cameraTranslationMatches("Turn right at dock 12, Lucia.", "21 numaralı iskelede sağa dön, Lucia."))
        assertFalse(cameraTranslationMatches("Jason: Do you see her?", "Jason: Onu görüyorsun."))
        assertTrue(cameraTranslationMatches("Don't open the gate!", "Kapıyı açma!"))
        assertFalse(cameraTranslationMatches("Don't open the gate!", "Kapıyı aç!"))
        assertTrue(cameraTranslationMatches("Meet me at 7:30 p.m.", "Saat 19:30'da buluşalım."))
    }

    private data class Request(val input: TranslationInput, val current: () -> Boolean, val done: (TranslationReply) -> Unit)
}
