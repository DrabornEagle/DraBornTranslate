// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.R
import com.draborneagle.draborntranslate.dp
import com.draborneagle.draborntranslate.filled
import com.draborneagle.draborntranslate.glyph
import com.draborneagle.draborntranslate.press
import com.draborneagle.draborntranslate.stack

internal object VoiceColors {
    val ink = 0xFF151022.toInt()
    val aqua = 0xFF90F6E8.toInt()
    val coral = 0xFFFFAF8A.toInt()
    val pink = 0xFFFFACD2.toInt()
    val lavender = 0xFFD9C8FF.toInt()
    val soft = 0xFFDFE6F7.toInt()
    val line = 0x426A92BE
}

internal fun Context.voiceArtwork() = ImageView(this).apply {
    setImageResource(R.drawable.live_audio_miami)
    scaleType = ImageView.ScaleType.CENTER_CROP
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val shade = intArrayOf(0xD9081022.toInt(), 0x29091225, 0x3D0A1426, 0xB8070A18.toInt())
    foreground = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, shade).apply {
        setColors(shade, floatArrayOf(0f, .23f, .64f, 1f))
    }
}

internal fun Context.voiceCard(captions: Boolean = false, compact: Boolean = false): LinearLayout = stack().apply {
    val vertical = dp(if (compact) 10 else 14)
    setPadding(dp(16), vertical, dp(16), vertical)
    background = if (captions) voiceGradient(24, 0xC16D6CB7.toInt(), 0xFA201833.toInt(), 0xFC101C30.toInt())
    else voiceGradient(21, 0x9E628EAB.toInt(), 0xEB17253B.toInt(), 0xF10E152A.toInt())
}

internal fun Context.voiceGlyph(resource: Int, accent: Int) = FrameLayout(this).apply {
    background = filled((accent and 0x00FFFFFF) or 0x23000000, 11)
    addView(glyph(resource, accent), FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.voiceMode(engine: AudioEngine, compact: Boolean, action: () -> Unit): Button {
    val normal = engine == AudioEngine.TOZ
    val accent = if (normal) VoiceColors.aqua else VoiceColors.pink
    val icon = if (normal) R.drawable.ic_mission_text else R.drawable.ic_controller
    val selected = intArrayOf(android.R.attr.state_selected)
    val tint = ColorStateList(arrayOf(selected, intArrayOf()), intArrayOf(VoiceColors.ink, accent))
    val base = if (normal) 0xFF164552.toInt() else 0xFF502744.toInt()
    val end = if (normal) 0xFF182A49.toInt() else 0xFF2D213F.toInt()
    val selectedStart = if (normal) accent else VoiceColors.coral
    val selectedEnd = if (normal) 0xFF8CC8FA.toInt() else 0xFFFC95D4.toInt()
    return press(engine.title, action = action).apply {
        textSize = 14f
        minHeight = dp(if (compact) 55 else 66)
        minimumHeight = minHeight
        val vertical = dp(if (compact) 5 else 8)
        setPadding(dp(8), vertical, dp(8), vertical)
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, icon, 0, 0)
        compoundDrawablePadding = dp(if (compact) 2 else 4)
        compoundDrawableTintList = tint
        setTextColor(ColorStateList(arrayOf(selected, intArrayOf()), intArrayOf(VoiceColors.ink, Palette.white)))
        background = StateListDrawable().apply {
            addState(selected, voiceRipple(voiceGradient(15, Palette.white, selectedStart, selectedEnd)))
            addState(intArrayOf(), voiceRipple(voiceGradient(15, (accent and 0x00FFFFFF) or 0x88000000.toInt(), base, end)))
        }
    }
}

internal fun Context.voiceAction(label: String, primary: Boolean, compact: Boolean, action: () -> Unit): Button =
    press(label, action = action).apply {
        textSize = 15f
        minHeight = dp(if (compact) 48 else 51)
        minimumHeight = minHeight
        val vertical = dp(if (compact) 6 else 9)
        setPadding(dp(10), vertical, dp(10), vertical)
        val disabled = intArrayOf(-android.R.attr.state_enabled)
        val text = ColorStateList(arrayOf(disabled, intArrayOf()), intArrayOf(
            VoiceColors.soft, if (primary) VoiceColors.ink else VoiceColors.pink,
        ))
        setTextColor(text)
        compoundDrawableTintList = text
        compoundDrawablePadding = dp(4)
        if (!primary) setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_portal_stop, 0, 0, 0)
        val face = if (primary) voiceGradient(15, 0xFFFFDED2.toInt(),
            0xFFFFCC94.toInt(), 0xFFFFA4B5.toInt(), 0xFFF28DCC.toInt())
        else voiceGradient(15, 0xFFA95B86.toInt(), 0xFF391C39.toInt(), 0xFF201B30.toInt())
        background = StateListDrawable().apply {
            addState(disabled, voiceGradient(15, VoiceColors.line, 0xFF1E2A43.toInt(), 0xFF141C2F.toInt()))
            addState(intArrayOf(), voiceRipple(face))
        }
    }

internal fun Context.voiceGradient(radius: Int, outline: Int, vararg colors: Int) =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), outline)
    }

private fun voiceRipple(face: GradientDrawable) =
    RippleDrawable(ColorStateList.valueOf(0x36FFFFFF), face, null)

internal class VoiceWave(context: Context) : View(context) {
    private val guides = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bars = Paint(Paint.ANTI_ALIAS_FLAG)
    private val history = FloatArray(40)
    private var last: SpeechMeter? = null

    fun level(meter: SpeechMeter?) {
        if (meter == null && last == null) return
        last = meter
        if (meter == null) history.fill(0f)
        else {
            history.copyInto(history, startIndex = 1)
            val volume = ((meter.db + 68f) / 50f).coerceIn(0f, 1f)
            history[history.lastIndex] = if (meter.talking) volume else volume * .3f
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bars.shader = if (w > 0) LinearGradient(0f, 0f, w.toFloat(), 0f,
            intArrayOf(VoiceColors.aqua, VoiceColors.lavender, VoiceColors.pink, VoiceColors.coral),
            null, Shader.TileMode.CLAMP) else null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val margin = context.dp(12).toFloat()
        val step = (width - margin * 2) / history.size
        if (step <= 0f) return
        val radius = step * .26f
        val center = height / 2f
        val gridInset = height * .2f
        guides.color = 0x2F81A7D0
        guides.strokeWidth = context.resources.displayMetrics.density * .65f
        for (index in 0..8) {
            val x = margin + (width - 2 * margin) * index / 8f
            canvas.drawLine(x, gridInset, x, height - gridInset, guides)
        }
        guides.color = 0x6285A6D4
        canvas.drawLine(margin, center, width - margin, center, guides)
        for (i in history.indices) {
            val x = margin + step * (i + .5f)
            val length = context.dp(2) + history[i] * height * .42f
            bars.alpha = if (last == null) 130 else 250
            canvas.drawRoundRect(x - radius, center - length, x + radius, center + length, radius, radius, bars)
        }
    }
}
