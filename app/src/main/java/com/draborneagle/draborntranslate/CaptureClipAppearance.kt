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

internal enum class ClipSubtitleColor(val label: String, val argb: Int) {
    WHITE("Beyaz", 0xfff6f7ff.toInt()),
    YELLOW("Sarı", 0xffffdf72.toInt()),
    CYAN("Mavi", 0xff80e7ff.toInt()),
    MINT("Yeşil", 0xff8af2ca.toInt()),
    PINK("Pembe", 0xffffafdf.toInt()),
}

internal data class ClipSubtitleAppearance(val size: Int, val color: ClipSubtitleColor) {
    fun style(target: TextView) {
        target.textSize = size.toFloat()
        target.setTextColor(color.argb)
    }

    fun save(context: Context) {
        context.getSharedPreferences("clip-subtitle-look", Context.MODE_PRIVATE).edit()
            .putInt("size", size).putString("color", color.name).apply()
    }

    companion object {
        const val MIN_SIZE = 12
        const val MAX_SIZE = 36

        fun load(context: Context): ClipSubtitleAppearance {
            val prefs = context.getSharedPreferences("clip-subtitle-look", Context.MODE_PRIVATE)
            val color = ClipSubtitleColor.entries.firstOrNull { it.name == prefs.getString("color", null) }
                ?: ClipSubtitleColor.WHITE
            return ClipSubtitleAppearance(prefs.getInt("size", 16).coerceIn(MIN_SIZE, MAX_SIZE), color)
        }
    }
}

internal fun Activity.showClipAppearance(
    current: ClipSubtitleAppearance, sample: String, changed: (ClipSubtitleAppearance) -> Unit,
): Dialog {
    val dialog = Dialog(this)
    var draft = current
    val preview = copy(sample.ifBlank { "Altyazı önizlemesi" }, current.size, current.color.argb, true).apply {
        gravity = Gravity.CENTER
        maxLines = 3
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = filled(0xff090e1c.toInt(), 14)
    }
    val sizeLabel = copy("Yazı boyutu · ${current.size}", 14, Palette.white, true)
    val colorButtons = mutableListOf<Pair<ClipSubtitleColor, TextView>>()
    fun showDraft() {
        draft.style(preview)
        sizeLabel.text = "Yazı boyutu · ${draft.size}"
        colorButtons.forEach { (color, button) ->
            button.isSelected = color == draft.color
            button.setTextColor(if (button.isSelected) Palette.background else color.argb)
            button.background = filled(if (button.isSelected) color.argb else Palette.surface, 13, color.argb)
        }
    }
    val panel = stack().apply {
        setPadding(dp(15), dp(15), dp(15), dp(10))
        background = blend(0xff28344b.toInt(), 0xff291d42.toInt(), 22)
        addView(copy("Altyazı ayarları", 21, Palette.white, true).apply { isAccessibilityHeading = true })
        addBelow(preview, 10)
        addBelow(sizeLabel, 10)
        addBelow(SeekBar(this@showClipAppearance).apply {
            minHeight = dp(44)
            max = ClipSubtitleAppearance.MAX_SIZE - ClipSubtitleAppearance.MIN_SIZE
            progress = draft.size - ClipSubtitleAppearance.MIN_SIZE
            contentDescription = "Altyazı yazı boyutu"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
                override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                    draft = draft.copy(size = value + ClipSubtitleAppearance.MIN_SIZE)
                    showDraft()
                }
            })
        }, 1)
        addBelow(copy("Yazı rengi", 14, Palette.white, true), 4)
        ClipSubtitleColor.entries.chunked(3).forEach { colors ->
            addBelow(row().apply {
                colors.forEachIndexed { index, color ->
                    val button = press(color.label) {
                        draft = draft.copy(color = color)
                        showDraft()
                    }
                    colorButtons += color to button
                    addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (index != colors.lastIndex) marginEnd = dp(6)
                    })
                }
            }, 6)
        }
        addBelow(row().apply {
            addView(press("Vazgeç") { dialog.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = dp(7)
            })
            addView(press("Uygula", Palette.mint) {
                draft.save(this@showClipAppearance)
                changed(draft)
                dialog.dismiss()
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }, 10)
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
