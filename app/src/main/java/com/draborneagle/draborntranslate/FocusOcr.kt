// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executor

/** Reads the same crop and text blocks for the image and clip translators. */
internal class FocusOcr : AutoCloseable {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun read(frame: Bitmap, region: FocusRegion): Task<List<FocusText>> {
        val crop = region.pixels(frame.width, frame.height)
        val cut = Bitmap.createBitmap(frame, crop.left, crop.top, crop.width(), crop.height())
        val bitmap = if (cut === frame || cut.config == Bitmap.Config.HARDWARE)
            checkNotNull(cut.copy(Bitmap.Config.ARGB_8888, false)) else cut
        if (cut !== frame && cut !== bitmap) cut.recycle()
        val factor = if (maxOf(bitmap.width, bitmap.height) < 1100) 2 else 1
        val input = if (factor == 1) bitmap else Bitmap.createScaledBitmap(
            bitmap, bitmap.width * factor, bitmap.height * factor, true,
        )
        val result = TaskCompletionSource<List<FocusText>>()
        try {
            recognizer.process(InputImage.fromBitmap(input, 0)).addOnCompleteListener(direct) { task ->
                try {
                    if (!task.isSuccessful) {
                        result.setException(task.exception ?: IllegalStateException("Oyun metni okunamadı."))
                        return@addOnCompleteListener
                    }
                    val candidates = task.result.textBlocks.mapNotNull { block ->
                        val raw = block.boundingBox ?: return@mapNotNull null
                        val source = block.lines.joinToString(" ") { it.text.trim() }.take(500)
                        if (source.count(Char::isLetter) < 2 || raw.height() < 6 * factor) return@mapNotNull null
                        val box = Rect(crop.left + raw.left / factor, crop.top + raw.top / factor,
                            crop.left + raw.right / factor, crop.top + raw.bottom / factor)
                        if (!box.intersect(crop) || box.width() <= 1 || box.height() <= 1) return@mapNotNull null
                        val sampleX = (raw.left - 4 * factor).coerceIn(0, input.width - 1)
                        val sampleY = (raw.top - 4 * factor).coerceIn(0, input.height - 1)
                        FocusText(box, source, null, input.getPixel(sampleX, sampleY))
                    }.sortedWith(compareBy({ it.box.top / 12 }, { it.box.left })).take(32)
                    result.setResult(candidates)
                } catch (failure: Exception) {
                    result.trySetException(failure)
                } finally {
                    if (input !== bitmap) input.recycle()
                    bitmap.recycle()
                }
            }
        } catch (failure: Exception) {
            if (input !== bitmap) input.recycle()
            bitmap.recycle()
            result.trySetException(failure)
        }
        return result.task
    }

    override fun close() = recognizer.close()

    private companion object {
        val direct = Executor { it.run() }
    }
}
