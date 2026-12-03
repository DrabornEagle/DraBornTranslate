// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.gametranslator.gametranslator_mobile.core.TextBox
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

internal data class CameraFrameRequest(val width: Int, val height: Int, val mode: CameraMode, val savedRegion: TextBox?)
internal data class CameraFrameReading(
    val region: TextBox,
    val viewport: TextBox,
    val text: List<CameraText>,
    val softEdges: Boolean,
    val observedAt: Long,
)

internal class CameraFrameAnalyzer(
    private val recognizer: TextRecognizer,
    private val main: Executor,
    private val read: (CameraFrameReading?) -> Unit,
) : ImageAnalysis.Analyzer {
    @Volatile var request: CameraFrameRequest? = null
    @Volatile var ocrAfter = 0L
    @Volatile private var sensorToView: Matrix? = null
    @Volatile private var subtitlePass = 0
    private var lastRequest: CameraFrameRequest? = null
    private var lastFrame = 0L

    override fun getTargetCoordinateSystem() = ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED

    override fun updateTransform(matrix: Matrix?) {
        if (sensorToView != matrix) sensorToView = matrix?.let(::Matrix)
    }

    override fun analyze(image: ImageProxy) {
        val target = request
        val transform = sensorToView
        val now = SystemClock.elapsedRealtime()
        if (target == null || transform == null || now < ocrAfter || now - lastFrame <
            (if (target.mode == CameraMode.SUBTITLES) 130L else 240L)) {
            image.close()
            return
        }
        if (target !== lastRequest) {
            subtitlePass = 0
            lastRequest = target
        }
        val pass = subtitlePass
        lastFrame = now
        var frame: CameraBitmap? = null
        try {
            frame = image.prepare(target, transform, pass)
            if (frame == null) {
                image.close()
                return
            }
            val submitted = frame
            recognizer.process(InputImage.fromBitmap(submitted.bitmap, 0)).addOnCompleteListener(main) { result ->
                try {
                    if (request !== target || sensorToView !== transform || now < ocrAfter) return@addOnCompleteListener
                    val lines = if (result.isSuccessful) result.result?.cameraLines(submitted.toView, target) else null
                    val texts = lines?.let { cameraText(it, submitted.searchRegion, target.mode, submitted.softEdges) }
                    if (target.mode == CameraMode.SUBTITLES && texts?.isEmpty() == true) {
                        // Try the original tones and a taller automatic band on subsequent frames.
                        subtitlePass = (pass + 1) % (if (target.savedRegion == null) 4 else 2)
                    }
                    read(texts?.let { CameraFrameReading(submitted.region, submitted.viewport, it, submitted.softEdges, now) })
                } finally {
                    submitted.bitmap.recycle()
                    image.close()
                }
            }
        } catch (error: Exception) {
            frame?.bitmap?.recycle()
            image.close()
            Log.w("PortalCamera", "Kamera karesi okunamadı", error)
            main.execute { if (request === target) read(null) }
        }
    }
}

private data class CameraBitmap(
    val bitmap: Bitmap,
    val toView: Matrix,
    val region: TextBox,
    val viewport: TextBox,
    val searchRegion: TextBox,
    val softEdges: Boolean,
)

private fun ImageProxy.prepare(target: CameraFrameRequest, sensorToView: Matrix, subtitlePass: Int): CameraBitmap? {
    val toView = Matrix()
    if (!imageInfo.sensorToBufferTransformMatrix.invert(toView)) return null
    toView.postConcat(sensorToView)
    val toBuffer = Matrix()
    if (!toView.invert(toBuffer)) return null

    val visible = RectF(cropRect)
    toView.mapRect(visible)
    if (!visible.intersect(0f, 0f, target.width.toFloat(), target.height.toFloat())) return null
    val viewport = visible.normalized(target)
    val region = cameraReadingRegion(viewport, target.mode, target.savedRegion)
    val search = if (subtitlePass >= 2) cameraReadingRegion(viewport, target.mode, target.savedRegion, widerSubtitles = true)
        else region
    val crop = RectF((search.left * target.width).toFloat(), (search.top * target.height).toFloat(),
        (search.right * target.width).toFloat(), (search.bottom * target.height).toFloat())
    toBuffer.mapRect(crop)
    val pixels = Rect()
    crop.roundOut(pixels)
    if (!pixels.intersect(cropRect) || !pixels.intersect(0, 0, width, height) ||
        pixels.width() < 24 || pixels.height() < 16) return null

    val w = pixels.width()
    val h = pixels.height()
    val luma = copyLuma(pixels)
    val softEdges = cameraHasSoftEdges(luma, w, h)
    val colors = if (target.mode == CameraMode.SUBTITLES && subtitlePass % 2 == 0) cameraSubtitlePixels(luma, w, h)
        else IntArray(luma.size) { cameraGray(luma[it].toInt() and 255) }
    // CameraController follows the sensor for analysis rotation even when the UI is locked.
    val rotation = cameraPreviewRotation(toView)
    val rotate = Matrix().apply { setRotate(rotation.toFloat()) }
    val rotatedBounds = RectF(0f, 0f, w.toFloat(), h.toFloat()).apply { rotate.mapRect(this) }
    val upright = Matrix(rotate).apply { postTranslate(-rotatedBounds.left, -rotatedBounds.top) }
    val boost = if (target.mode == CameraMode.SUBTITLES) (1440f / rotatedBounds.width()).coerceIn(1f, 1.85f) else 1f
    val base = Bitmap.createBitmap(colors, w, h, Bitmap.Config.ARGB_8888)
    val prepared = try {
        Bitmap.createBitmap(base, 0, 0, w, h, rotate, false)
    } catch (error: Exception) {
        base.recycle()
        throw error
    }
    if (prepared !== base) base.recycle()
    val bitmap = try {
        if (boost == 1f) prepared else Bitmap.createScaledBitmap(prepared,
            (prepared.width * boost).roundToInt(), (prepared.height * boost).roundToInt(), true)
    } catch (error: Exception) {
        prepared.recycle()
        throw error
    }
    upright.postScale(bitmap.width / prepared.width.toFloat(), bitmap.height / prepared.height.toFloat())
    if (bitmap !== prepared) prepared.recycle()
    val bitmapToView = Matrix()
    if (!upright.invert(bitmapToView)) {
        bitmap.recycle()
        return null
    }
    bitmapToView.postTranslate(pixels.left.toFloat(), pixels.top.toFloat())
    bitmapToView.postConcat(toView)
    return CameraBitmap(bitmap, bitmapToView, region, viewport, search, softEdges)
}

private fun ImageProxy.copyLuma(crop: Rect): ByteArray {
    val plane = planes.first()
    val source = plane.buffer.duplicate()
    val base = source.position()
    val bytes = ByteArray(crop.width() * crop.height())
    for (row in 0 until crop.height()) {
        val start = base + (crop.top + row) * plane.rowStride + crop.left * plane.pixelStride
        if (plane.pixelStride == 1) {
            source.position(start)
            source.get(bytes, row * crop.width(), crop.width())
        } else {
            for (column in 0 until crop.width()) {
                bytes[row * crop.width() + column] = source.get(start + column * plane.pixelStride)
            }
        }
    }
    return bytes
}

private fun Text.cameraLines(toView: Matrix, target: CameraFrameRequest): List<CameraLine> =
    textBlocks.flatMapIndexed { index, block ->
        block.lines.mapNotNull { item ->
            val box = item.boundingBox ?: return@mapNotNull null
            val visible = RectF(box).apply { toView.mapRect(this) }
            if (visible.height() < 3f) return@mapNotNull null
            CameraLine(item.text, visible.normalized(target), index, item.confidence)
        }
    }

private fun RectF.normalized(target: CameraFrameRequest) = TextBox(left.toDouble() / target.width,
    top.toDouble() / target.height, right.toDouble() / target.width, bottom.toDouble() / target.height)

internal fun cameraPreviewRotation(bufferToView: Matrix): Int {
    val axis = floatArrayOf(1f, 0f)
    bufferToView.mapVectors(axis)
    val turns = (atan2(axis[1].toDouble(), axis[0].toDouble()) / (PI / 2)).roundToInt()
    return ((turns + 4) % 4) * 90
}
