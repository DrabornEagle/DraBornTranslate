// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

private const val LOOK = "clip-subtitle-look"

internal enum class ClipSubtitleColor(val label: String, val argb: Int) {
    WHITE("Beyaz", 0xfff6f7ff.toInt()),
    YELLOW("Sarı", 0xffffdf72.toInt()),
    CYAN("Mavi", 0xff80e7ff.toInt()),
    MINT("Yeşil", 0xff8af2ca.toInt()),
    PINK("Pembe", 0xffffafdf.toInt()),
}

internal enum class ClipBandColor(val label: String, val rgb: Int) {
    BLACK("Siyah", 0x000000),
    NAVY("Lacivert", 0x0c1224),
    WHITE("Beyaz", 0xffffff),
    PURPLE("Mor", 0x493264),
    GREEN("Yeşil", 0x184437),
}

internal data class ClipSubtitlePosition(val x: Float, val y: Float) {
    fun clamped() = ClipSubtitlePosition(fraction(x, .5f), fraction(y, 1f))

    fun moved(dx: Float, dy: Float, horizontalRoom: Float, verticalRoom: Float): ClipSubtitlePosition =
        ClipSubtitlePosition(
            if (horizontalRoom > 0f) x + dx / horizontalRoom else x,
            if (verticalRoom > 0f) y + dy / verticalRoom else y,
        ).clamped()

    companion object {
        val bottom = ClipSubtitlePosition(.5f, 1f)

        private fun fraction(value: Float, fallback: Float): Float =
            if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
    }
}

internal enum class ClipDisplayMode(val label: String, val subtitles: Boolean, val lens: Boolean) {
    BOTH("Altyazı + Lens", true, true),
    SUBTITLES("Yalnızca altyazı", true, false),
    LENS("Yalnızca Lens", false, true),
    OFF("Çeviri kapalı", false, false);

    fun drawsLens(origin: ClipOrigin): Boolean =
        lens && (origin == ClipOrigin.SCREEN || !subtitles && origin == ClipOrigin.SUBTITLE)

    fun save(context: Context) {
        context.getSharedPreferences(LOOK, Context.MODE_PRIVATE).edit().putString("display", name).apply()
    }

    companion object {
        fun load(context: Context): ClipDisplayMode {
            val name = context.getSharedPreferences(LOOK, Context.MODE_PRIVATE).getString("display", null)
            return entries.firstOrNull { it.name == name } ?: BOTH
        }
    }
}

internal data class ClipSubtitleAppearance(
    val size: Int,
    val color: ClipSubtitleColor,
    val background: ClipBandColor = ClipBandColor.NAVY,
    val opacity: Int = 87,
    val position: ClipSubtitlePosition = ClipSubtitlePosition.bottom,
) {
    val backgroundArgb: Int get() = ((opacity.coerceIn(0, 100) * 255f / 100f).roundToInt() shl 24) or background.rgb

    fun style(target: TextView) {
        target.textSize = size.toFloat()
        target.setTextColor(color.argb)
        target.background = target.context.filled(backgroundArgb, 10)
        val shadowColor = if (Color.luminance(color.argb) > .5) Color.BLACK else Color.WHITE
        val shadow = if (opacity < 55) target.context.dp(2).toFloat() else 0f
        target.setShadowLayer(shadow, 0f, if (shadow > 0f) 1f else 0f, shadowColor)
    }

    fun save(context: Context) {
        val offset = position.clamped()
        context.getSharedPreferences(LOOK, Context.MODE_PRIVATE).edit().putInt("size", size)
            .putString("color", color.name).putString("background", background.name).putInt("opacity", opacity)
            .putFloat("positionX", offset.x).putFloat("positionY", offset.y).apply()
    }

    companion object {
        const val MIN_SIZE = 12
        const val MAX_SIZE = 36

        fun load(context: Context): ClipSubtitleAppearance {
            val prefs = context.getSharedPreferences(LOOK, Context.MODE_PRIVATE)
            val colorName = prefs.getString("color", null)
            val backgroundName = prefs.getString("background", null)
            val color = ClipSubtitleColor.entries.firstOrNull { it.name == colorName } ?: ClipSubtitleColor.WHITE
            val background = ClipBandColor.entries.firstOrNull { it.name == backgroundName } ?: ClipBandColor.NAVY
            val position = ClipSubtitlePosition(prefs.getFloat("positionX", .5f), prefs.getFloat("positionY", 1f)).clamped()
            return ClipSubtitleAppearance(prefs.getInt("size", 16).coerceIn(MIN_SIZE, MAX_SIZE), color,
                background, prefs.getInt("opacity", 87).coerceIn(0, 100), position)
        }
    }
}

internal fun Activity.showClipAppearance(
    current: ClipSubtitleAppearance, sample: String, changed: (ClipSubtitleAppearance) -> Unit, move: () -> Unit,
): Dialog {
    val dialog = Dialog(this)
    var draft = current
    val preview = copy(sample.ifBlank { "Altyazı önizlemesi" }, current.size, current.color.argb, true).apply {
        gravity = Gravity.CENTER
        maxLines = 3
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }
    val sizeLabel = copy("", 14, Palette.white, true)
    val transparencyLabel = copy("", 14, Palette.white, true)
    val refreshSwatches = mutableListOf<() -> Unit>()

    fun showDraft() {
        draft.style(preview)
        sizeLabel.text = "Yazı boyutu · ${draft.size}"
        transparencyLabel.text = "Arka plan saydamlığı · %${100 - draft.opacity}"
        refreshSwatches.forEach { it() }
    }

    fun slider(label: String, maximum: Int, value: Int, update: (Int) -> Unit) = SeekBar(this).apply {
        minHeight = dp(44)
        max = maximum
        progress = value
        contentDescription = label
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                update(value)
                showDraft()
            }
        })
    }

    fun LinearLayout.swatches(
        labels: List<Pair<String, Int>>, selected: () -> Int, choose: (Int) -> Unit,
    ) {
        labels.indices.chunked(3).forEach { indices ->
            addBelow(row().apply {
                indices.forEachIndexed { index, option ->
                    val (label, argb) = labels[option]
                    val button = press(label) {
                        choose(option)
                        showDraft()
                    }
                    refreshSwatches += {
                        button.isSelected = selected() == option
                        button.setTextColor(if (button.isSelected && Color.luminance(argb) > .45) Palette.background
                            else Palette.white)
                        button.background = filled(if (button.isSelected) argb else Palette.surface, 13, argb)
                    }
                    addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (index != indices.lastIndex) marginEnd = dp(6)
                    })
                }
            }, 6)
        }
    }

    fun applyDraft() {
        draft.save(this)
        changed(draft)
        dialog.dismiss()
    }

    val panel = stack().apply {
        setPadding(dp(15), dp(15), dp(15), dp(10))
        background = blend(0xff28344b.toInt(), 0xff291d42.toInt(), 22)
        addView(copy("Altyazı ayarları", 21, Palette.white, true).apply { isAccessibilityHeading = true })
        addBelow(stack().apply {
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = blend(0xff667c9b.toInt(), 0xff324c73.toInt(), 14)
            addView(preview)
        }, 10)
        addBelow(sizeLabel, 10)
        addBelow(slider("Altyazı yazı boyutu", ClipSubtitleAppearance.MAX_SIZE - ClipSubtitleAppearance.MIN_SIZE,
            draft.size - ClipSubtitleAppearance.MIN_SIZE) {
            draft = draft.copy(size = it + ClipSubtitleAppearance.MIN_SIZE)
        }, 2)
        addBelow(copy("Yazı rengi", 14, Palette.white, true), 4)
        swatches(ClipSubtitleColor.entries.map { it.label to it.argb }, { draft.color.ordinal }) {
            draft = draft.copy(color = ClipSubtitleColor.entries[it])
        }
        addBelow(copy("Arka plan rengi", 14, Palette.white, true), 9)
        swatches(ClipBandColor.entries.map { it.label to (it.rgb or 0xff000000.toInt()) }, { draft.background.ordinal }) {
            draft = draft.copy(background = ClipBandColor.entries[it])
        }
        addBelow(transparencyLabel, 9)
        addBelow(slider("Altyazı arka planı saydamlığı", 100, 100 - draft.opacity) {
            draft = draft.copy(opacity = 100 - it)
        }, 2)
        addBelow(copy("Altyazı konumu", 14, Palette.white, true), 4)
        addBelow(row().apply {
            listOf("Üst" to 0f, "Orta" to .5f, "Alt" to 1f).forEachIndexed { index, (label, y) ->
                val button = press(label) {
                    draft = draft.copy(position = ClipSubtitlePosition(.5f, y))
                    showDraft()
                }
                refreshSwatches += {
                    button.isSelected = draft.position == ClipSubtitlePosition(.5f, y)
                    button.setTextColor(if (button.isSelected) Palette.background else Palette.white)
                    button.background = filled(if (button.isSelected) Palette.mint else Palette.surface, 13, Palette.border)
                }
                addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index < 2) marginEnd = dp(6)
                })
            }
        }, 5)
        addBelow(press("Videoda sürükleyerek taşı") {
            applyDraft()
            move()
        }, 6)
        addBelow(row().apply {
            addView(press("Vazgeç") { dialog.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = dp(7)
            })
            addView(press("Uygula", Palette.mint) { applyDraft() }, LinearLayout.LayoutParams(0, -2, 1f))
        }, 8)
    }
    showDraft()
    dialog.setContentView(ScrollView(this).apply { addView(panel) })
    dialog.show()
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setDimAmount(.7f)
        setLayout(dp((resources.configuration.screenWidthDp - 24).coerceIn(245, 480)), WindowManager.LayoutParams.WRAP_CONTENT)
    }
    return dialog
}
