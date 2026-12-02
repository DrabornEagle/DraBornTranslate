// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import com.draborneagle.draborntranslate.Miami
import com.draborneagle.draborntranslate.dp
import com.gametranslator.gametranslator_mobile.core.TextBox
import kotlin.math.roundToInt

internal data class CameraFocusMark(val x: Float, val y: Float, val color: Int)

internal class CameraOverlay(context: Context, private val selected: (TextBox) -> Unit) : View(context) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Miami.aqua
        strokeWidth = context.dp(2).toFloat()
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(context.dp(8).toFloat(), context.dp(4).toFloat()), 0f)
    }
    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xED0B1020.toInt() }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1).toFloat()
    }
    private var frameRect: RectF? = null
    private val focusStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(2).toFloat()
    }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    var region: TextBox? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var viewport: TextBox? = null
        set(value) {
            if (field == value) return
            field = value
            updateFrame()
        }
    var editing = false
        set(value) {
            field = value
            drag = null
            invalidate()
        }
    var translations = emptyList<CameraTranslation>()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var focus: CameraFocusMark? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private var startX = 0.0
    private var startY = 0.0
    private var drag: TextBox? = null

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateFrame()

    private fun updateFrame() {
        frameRect = viewport?.pixels()?.takeIf { it.width() > frame.strokeWidth && it.height() > frame.strokeWidth }
            ?.apply { inset(frame.strokeWidth / 2, frame.strokeWidth / 2) }
        frame.shader = frameRect?.let {
            LinearGradient(it.left, it.top, it.right, it.bottom, Miami.pink, Miami.aqua, Shader.TileMode.CLAMP)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        (drag ?: region)?.let { bounds ->
            val rect = bounds.pixels()
            val radius = context.dp(8).toFloat()
            if (editing) {
                canvas.save()
                frameRect?.let { canvas.clipRect(it) }
                canvas.clipOutRect(rect)
                canvas.drawColor(0x69050713)
                canvas.restore()
            }
            canvas.drawRoundRect(rect, radius, radius, line)
        }
        if (!editing) {
            translations.asReversed().forEach { drawTranslation(canvas, it) }
            focus?.let { target ->
                focusStroke.color = target.color
                canvas.drawCircle(target.x, target.y, context.dp(22).toFloat(), focusStroke)
            }
        }
        frameRect?.let { canvas.drawRect(it, frame) }
    }

    private fun drawTranslation(canvas: Canvas, translation: CameraTranslation) {
        val box = translation.text.box.pixels()
        val margin = context.dp(4).toFloat()
        if (!box.intersect(margin, margin, width - margin, height - margin)) return
        label.textSize = (box.height() * .68f).coerceIn(context.dp(11).toFloat(), context.dp(20).toFloat())
        val padding = context.dp(5).toFloat()
        val natural = label.measureText(translation.turkish) + padding * 2
        val labelWidth = maxOf(natural, box.width()).coerceAtMost(minOf(width - margin * 2, maxOf(box.width(), width * .63f)))
        val available = (labelWidth - padding * 2).roundToInt()
        if (available <= 0) return
        val layout = StaticLayout.Builder.obtain(translation.turkish, 0, translation.turkish.length, label, available)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END).build()
        val labelHeight = maxOf(box.height(), layout.height + padding * 2).coerceAtMost(height - margin * 2)
        val left = box.left.coerceIn(margin, maxOf(margin, width - margin - labelWidth))
        val top = box.top.coerceIn(margin, maxOf(margin, height - margin - labelHeight))
        val rect = RectF(left, top, left + labelWidth, top + labelHeight)
        canvas.drawRoundRect(rect, padding, padding, background)
        canvas.save()
        canvas.clipRect(rect)
        canvas.translate(left + padding, top + (labelHeight - layout.height) / 2)
        layout.draw(canvas)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editing || width == 0 || height == 0) return false
        val x = event.x.toDouble() / width
        val y = event.y.toDouble() / height
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = x
                startY = y
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                drag = cameraRegion(startX, startY, x, y)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                parent.requestDisallowInterceptTouchEvent(false)
                val result = cameraRegion(startX, startY, x, y)
                drag = null
                if (result != null) selected(result) else performClick()
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                drag = null
                invalidate()
            }
        }
        return true
    }

    override fun performClick() = super.performClick()

    private fun TextBox.pixels(): RectF {
        val viewWidth = this@CameraOverlay.width
        val viewHeight = this@CameraOverlay.height
        return RectF((left * viewWidth).toFloat(), (top * viewHeight).toFloat(),
            (right * viewWidth).toFloat(), (bottom * viewHeight).toFloat())
    }
}
