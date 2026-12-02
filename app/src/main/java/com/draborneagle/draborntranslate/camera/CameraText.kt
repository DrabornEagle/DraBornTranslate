// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import com.draborneagle.draborntranslate.ReadingArea
import com.gametranslator.gametranslator_mobile.core.OcrNoise
import com.gametranslator.gametranslator_mobile.core.TextBox
import com.gametranslator.gametranslator_mobile.core.TextMatch
import com.gametranslator.gametranslator_mobile.core.UiPrompts
import kotlin.math.abs

internal enum class CameraMode(val label: String, val area: ReadingArea, val defaultRegion: TextBox) {
    SUBTITLES("Altyazı", ReadingArea.SUBTITLES, TextBox(.06, .60, .94, .97)),
    SCREEN("Ekran metni", ReadingArea.GAME_TEXT, TextBox(.035, .035, .965, .965)),
}

internal data class CameraLine(val text: String, val box: TextBox, val block: Int, val confidence: Float)
internal data class CameraText(val source: String, val box: TextBox) {
    val key = cameraTextKey(source)
}

internal fun cameraTextKey(text: String): String {
    val ending = text.trimEnd(' ', '"', '”', '’', ')', ']').lastOrNull()
    return TextMatch.normalize(text) + if (ending == '?' || ending == '!') ending else ""
}

internal fun cameraText(lines: List<CameraLine>, region: TextBox, mode: CameraMode, softEdges: Boolean = false): List<CameraText> {
    val accepted = lines.asSequence().filter { line ->
        val confidenceFloor = if (mode == CameraMode.SUBTITLES && line.text.count(Char::isLetter) >= 12) .32f else .46f
        line.box.centerX in region.left..region.right && line.box.centerY in region.top..region.bottom &&
            line.box.height in .004..0.18 && (line.confidence <= 0f || line.confidence >= confidenceFloor)
    }.map { it.copy(text = OcrNoise.clean(it.text).take(220)) }
        .filter { it.text.count(Char::isLetter) >= 2 && !OcrNoise.looksGarbled(it.text) }.toList()
    return when (mode) {
        CameraMode.SUBTITLES -> listOfNotNull(subtitle(accepted, region, softEdges))
        CameraMode.SCREEN -> accepted.groupBy(CameraLine::block).values
            .filter { block -> !softEdges || block.all { it.confidence >= .65f } }
            .map { block -> combine(block.sortedBy { it.box.top }.take(4)) }
            .sortedWith(compareBy({ it.box.top }, { it.box.left }))
            .distinctBy(CameraText::key).take(6)
    }
}

private fun subtitle(lines: List<CameraLine>, region: TextBox, softEdges: Boolean): CameraText? {
    val candidates = lines.filter { line ->
        val text = line.text
        val control = UiPrompts.isCommand(text) || UiPrompts.translate(text) != null
        val punctuation = text.trimEnd('"', '”', '’', ')', ']').lastOrNull() in listOf('.', '!', '?', '…')
        line.box.height <= .12 &&
            abs(line.box.centerX - region.centerX) <= region.width * .24 && (!control || punctuation)
    }
    val anchor = candidates.minByOrNull { line ->
        abs(line.box.centerX - region.centerX) / region.width +
            (region.bottom - line.box.centerY) / region.height * .13 -
            minOf(line.text.length, 55) * .0025
    } ?: return null
    val group = candidates.filter { line ->
        val distance = abs(line.box.centerY - anchor.box.centerY)
        line == anchor || (distance in anchor.box.height * .52..anchor.box.height * 2.45 &&
            line.box.height / anchor.box.height in .60..1.65 &&
            abs(line.box.centerX - anchor.box.centerX) <= region.width * (if (line.block == anchor.block) .24 else .14) &&
            (line.block == anchor.block || minOf(line.box.right, anchor.box.right) > maxOf(line.box.left, anchor.box.left)))
    }.sortedBy { abs(it.box.centerY - anchor.box.centerY) }.take(3).sortedBy { it.box.top }
    return if (!softEdges || group.all { it.confidence <= 0f || it.confidence >= .55f }) combine(group) else null
}

private fun combine(lines: List<CameraLine>): CameraText = CameraText(
    lines.joinToString(" ") { it.text }.take(420),
    TextBox(lines.minOf { it.box.left }, lines.minOf { it.box.top },
        lines.maxOf { it.box.right }, lines.maxOf { it.box.bottom }),
)

internal val TextBox.width get() = right - left
internal val TextBox.height get() = bottom - top
internal val TextBox.centerX get() = (left + right) / 2
internal val TextBox.centerY get() = (top + bottom) / 2

internal fun cameraReadingRegion(
    viewport: TextBox,
    mode: CameraMode,
    saved: TextBox?,
    widerSubtitles: Boolean = false,
): TextBox {
    if (saved != null) {
        val clipped = TextBox(maxOf(saved.left, viewport.left), maxOf(saved.top, viewport.top),
            minOf(saved.right, viewport.right), minOf(saved.bottom, viewport.bottom))
        if (clipped.width >= viewport.width * .12 && clipped.height >= viewport.height * .06) return clipped
    }
    val band = if (widerSubtitles && mode == CameraMode.SUBTITLES) TextBox(.06, .48, .94, .99) else mode.defaultRegion
    return TextBox(viewport.left + band.left * viewport.width, viewport.top + band.top * viewport.height,
        viewport.left + band.right * viewport.width, viewport.top + band.bottom * viewport.height)
}

internal fun cameraRegion(startX: Double, startY: Double, endX: Double, endY: Double): TextBox? {
    val region = TextBox(minOf(startX, endX).coerceIn(0.0, 1.0), minOf(startY, endY).coerceIn(0.0, 1.0),
        maxOf(startX, endX).coerceIn(0.0, 1.0), maxOf(startY, endY).coerceIn(0.0, 1.0))
    return region.takeIf { it.width >= .14 && it.height >= .07 }
}
