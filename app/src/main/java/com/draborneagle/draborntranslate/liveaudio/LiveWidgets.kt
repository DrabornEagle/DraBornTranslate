// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

internal object LiveColors {
    val ink = 0xFF100F1C.toInt()
    val card = 0xFF1B1830.toInt()
    val edge = 0xFF403350.toInt()
    val white = 0xFFFAF6FF.toInt()
    val mist = 0xFFC9C0DA.toInt()
    val pink = 0xFFFF84BB.toInt()
    val aqua = 0xFF68E8DF.toInt()
    val lavender = 0xFFC8A6FF.toInt()
    val peach = 0xFFFFB084.toInt()
}

internal fun Context.liveDp(px: Int) = (px * resources.displayMetrics.density).roundToInt()
internal fun Context.liveColumn() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.liveRow() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

internal fun Context.liveText(value: String, size: Int, color: Int = LiveColors.white, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        includeFontPadding = false
        setLineSpacing(liveDp(3).toFloat(), 1f)
    }

internal fun Context.pill(color: Int, radius: Int = 18, edge: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = liveDp(radius).toFloat()
    if (edge != 0) setStroke(liveDp(1), edge)
}

internal fun Context.liveGradient(colors: IntArray, radius: Int = 18) =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = liveDp(radius).toFloat() }

internal fun Context.liveButton(label: String, accent: Int = LiveColors.lavender, filled: Boolean = false, tap: () -> Unit) =
    Button(this).apply {
        text = label
        isAllCaps = false
        gravity = Gravity.CENTER
        textSize = 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minWidth = 0
        minimumWidth = 0
        minHeight = context.liveDp(48)
        minLines = 1
        setPadding(context.liveDp(8), context.liveDp(8), context.liveDp(8), context.liveDp(8))
        paintLiveButton(this, accent, filled)
        setOnClickListener { tap() }
    }

internal fun paintLiveButton(button: Button, accent: Int, filled: Boolean) {
    val context = button.context
    button.setTextColor(if (filled) LiveColors.ink else accent)
    button.background = RippleDrawable(ColorStateList.valueOf(0x30FFFFFF),
        context.pill(if (filled) accent else LiveColors.card, 14, if (filled) 0 else LiveColors.edge), null)
}

internal fun LinearLayout.liveAdd(view: View, gap: Int = 0) {
    addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.liveDp(gap) })
}

internal fun LinearLayout.liveWeight(view: View, gap: Int = 0) {
    addView(view, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = context.liveDp(gap) })
}

internal fun Activity.livePage(title: String): Pair<LinearLayout, ScrollView> {
    val root = liveColumn()
    root.background = liveGradient(intArrayOf(0xFF1F1532.toInt(), LiveColors.ink, 0xFF111E31.toInt()), 0)
    root.setOnApplyWindowInsetsListener { view, inset ->
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val bars = inset.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        }
        inset
    }
    val header = liveRow().apply {
        setPadding(liveDp(12), liveDp(5), liveDp(12), liveDp(5))
        addView(liveButton("‹", LiveColors.aqua) { finish() }.apply { contentDescription = "Geri"; textSize = 23f },
            LinearLayout.LayoutParams(liveDp(48), -2))
        addView(liveText(title, 21, LiveColors.white, true), LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = liveDp(12)
        })
    }
    root.liveAdd(header)
    val body = liveColumn().apply { setPadding(liveDp(16), liveDp(6), liveDp(16), liveDp(24)) }
    val scroll = ScrollView(this).apply { isFillViewport = true; addView(body) }
    root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    setContentView(root)
    return body to scroll
}

internal object LiveAudioEntry {
    @JvmStatic fun add(activity: Activity, content: LinearLayout) {
        with(activity) {
            val card = liveRow().apply {
                background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF),
                    liveGradient(intArrayOf(0xFF5A2A72.toInt(), 0xFF8C3C72.toInt(), 0xFF315B68.toInt())), null)
                setPadding(liveDp(14), liveDp(13), liveDp(14), liveDp(13))
                isFocusable = true
                minimumHeight = liveDp(76)
                contentDescription = "Canlı Ses Çevirisi"
                setOnClickListener { startActivity(Intent(activity, LiveAudioActivity::class.java)) }
                addView(MicWave(activity).apply { setSignal(-26f, true, false) },
                    LinearLayout.LayoutParams(liveDp(42), liveDp(34)))
                addView(liveColumn().apply {
                    liveAdd(liveText("Canlı Ses Çevirisi", 18, LiveColors.white, true))
                    liveAdd(liveText("Portal sesini Türkçe altyazıya dönüştür", 12, LiveColors.white), 4)
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = liveDp(10) })
                addView(liveText("›", 28, LiveColors.aqua, true))
            }
            content.liveAdd(card, 12)
        }
    }
}

internal class MicWave(context: Context) : View(context) {
    private val samples = FloatArray(25)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var speaking = false
    private var clip = false

    private var updates = 0
    fun setSignal(db: Float, voice: Boolean, clipped: Boolean) {
        val signal = ((db + 67) / 54).coerceIn(0f, 1f)
        if (updates++ == 0 && signal > 0f) {
            samples.indices.forEach { samples[it] = signal * (.22f + (it % 7) * .107f) }
        } else {
            samples.copyInto(samples, 0, 1)
            samples[samples.lastIndex] = signal
        }
        speaking = voice
        clip = clipped
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val spacing = width.toFloat() / samples.size
        val radius = (spacing * .26f).coerceAtLeast(.75f)
        val cy = height / 2f
        for (index in samples.indices) {
            val amp = (samples[index] * .75f + .045f) * cy
            paint.color = when {
                clip -> LiveColors.peach
                speaking -> if (index % 3 == 0) LiveColors.pink else LiveColors.aqua
                else -> LiveColors.lavender
            }
            paint.alpha = 75 + (index * 180 / samples.size)
            val x = (index + .5f) * spacing
            canvas.drawRoundRect(x - radius, cy - amp, x + radius, cy + amp, radius, radius, paint)
        }
    }
}

internal class CaptionCanvas(
    context: Context,
    private val move: (Float, Float, Boolean) -> Unit,
    private val tap: () -> Unit,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var preference = CaptionStyle()
    private var cue: LiveCaption? = null
    private var fill: StaticLayout? = null
    private var stroke: StaticLayout? = null
    private var translationWidth = 0
    private var panel = RectF()
    private var touchX = 0f
    private var touchY = 0f
    private var drag = false
    private var downInside = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun show(style: CaptionStyle, line: LiveCaption?) {
        if (style == preference && line == cue) return
        preference = style
        cue = line
        contentDescription = line?.let {
            listOfNotNull(it.speaker?.takeIf { preference.showSpeaker }, it.turkish,
                it.english.takeIf { preference.showEnglish && it.isNotBlank() }).joinToString(". ")
        } ?: "Altyazı alanı"
        prepare()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { prepare() }

    private fun prepare() {
        val line = cue
        if (line == null || width < 50 || height < 25) {
            fill = null
            stroke = null
            panel = RectF()
            invalidate()
            return
        }
        val style = preference
        val name = line.speaker?.takeIf { style.showSpeaker }?.plus("  ").orEmpty()
        val english = line.english.takeIf { style.showEnglish && it.isNotBlank() }?.let { "\n" + it }.orEmpty()
        val raw = name + line.turkish + english
        val words = SpannableString(raw)
        if (name.isNotEmpty() && style.speakerColors) {
            val colors = listOf(LiveColors.pink, LiveColors.aqua, LiveColors.peach, LiveColors.lavender)
            words.setSpan(ForegroundColorSpan(colors[Math.floorMod(name.hashCode(), colors.size)]), 0, name.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val layoutWidth = (width - 38 * density).toInt().coerceAtLeast(20)
        val textSize = style.size * resources.displayMetrics.scaledDensity
        val align = when (style.alignment) {
            CaptionAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
            CaptionAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            CaptionAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }
        fun layout(text: CharSequence, size: Float, outline: Boolean, limited: Boolean = false): StaticLayout {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (outline) Color.BLACK else style.textColor
                this.textSize = size
                typeface = Typeface.create(style.font.family, if (style.bold) Typeface.BOLD else Typeface.NORMAL)
                if (outline) {
                    this.style = Paint.Style.STROKE
                    strokeWidth = maxOf(2f, size * .105f)
                    strokeJoin = Paint.Join.ROUND
                } else if (style.shadow) setShadowLayer(3.6f * density, 0f, 1.7f * density, Color.BLACK)
            }
            val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, layoutWidth)
                .setAlignment(align).setIncludePad(false).setLineSpacing(style.lineSpacing * density, 1f)
            if (limited) builder.setMaxLines(style.maxLines + if (english.isBlank()) 0 else 2)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
            return builder.build()
        }
        var size = textSize
        var rendered = layout(words, size, false)
        val limit = style.maxLines + if (english.isBlank()) 0 else 2
        while (size > textSize * .57f && (rendered.lineCount > limit || rendered.height > height * .72f)) {
            size *= .90f
            rendered = layout(words, size, false)
        }
        if (rendered.lineCount > limit) rendered = layout(words, size, false, true)
        fill = rendered
        stroke = if (style.outline) layout(raw, size, true, true) else null
        translationWidth = layoutWidth
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val layout = fill ?: return
        val margin = 10 * density
        val padding = 9 * density
        val wanted = width * preference.x
        // The layout is almost as wide as the display. Its measured ink bounds can still move sideways.
        var min = translationWidth.toFloat()
        var max = 0f
        for (line in 0 until layout.lineCount) {
            min = minOf(min, layout.getLineLeft(line))
            max = maxOf(max, layout.getLineRight(line))
        }
        val left = (wanted - (min + max) / 2).coerceIn(margin + padding - min,
            (width - margin - padding - max).coerceAtLeast(margin + padding - min))
        val top = (height * preference.y - layout.height / 2f).coerceIn(margin + padding,
            (height - margin - padding - layout.height).coerceAtLeast(margin + padding))
        panel = RectF(left + min - padding, top - padding, left + max + padding, top + layout.height + padding)
        if (preference.panelEnabled) {
            screenPaint.color = preference.panelColor and 0x00FFFFFF or
                (((100 - preference.transparency) * 255 / 100).coerceIn(0, 255) shl 24)
            canvas.drawRoundRect(panel, 13 * density, 13 * density, screenPaint)
        }
        canvas.save()
        canvas.translate(left, top)
        stroke?.draw(canvas)
        layout.draw(canvas)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = event.x
                touchY = event.y
                drag = false
                downInside = panel.contains(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (downInside) {
                if (abs(event.x - touchX) > slop || abs(event.y - touchY) > slop) drag = true
                if (drag && width > 0 && height > 0) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    move((event.x / width).coerceIn(.02f, .98f), (event.y / height).coerceIn(.04f, .96f), false)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (drag && width > 0 && height > 0) move((event.x / width).coerceIn(.02f, .98f),
                    (event.y / height).coerceIn(.04f, .96f), true) else performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        tap()
        return true
    }
}
