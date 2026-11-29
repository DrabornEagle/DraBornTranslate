// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import java.util.Locale

internal class CaptionSettingsDialog(
    private val activity: Activity,
    initial: CaptionStyle,
    private val change: (CaptionStyle) -> Unit,
) {
    private var style = initial
    private val dialog = Dialog(activity)
    private val area = activity.liveColumn()
    private val fields = activity.liveColumn()
    private val sample = LiveCaption("We gotta lay low for a while.", "Bir süre ortalıkta görünmemeliyiz.",
        speaker = "Lucia", wallTime = 0, startMs = 0, endMs = 0, sessionStarted = 0)
    private val preview = CaptionCanvas(activity, { x, y, commit ->
        style = style.copy(x = x, y = y)
        previewStyle(commit)
    }, {})

    fun show() = with(activity) {
        area.background = pill(LiveColors.ink, 23, LiveColors.edge)
        area.setPadding(liveDp(13), liveDp(11), liveDp(13), liveDp(8))
        area.liveAdd(liveRow().apply {
            addView(liveText("Altyazı Ayarları", 20, LiveColors.white, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(liveButton("Bitti", LiveColors.aqua, true) { dialog.dismiss() }, LinearLayout.LayoutParams(liveDp(65), -2))
        })
        area.addView(preview, LinearLayout.LayoutParams(-1, liveDp(135)).apply { topMargin = liveDp(8) })
        area.liveAdd(liveText("Önizleme · Altyazıyı sürükleyebilirsin", 12, LiveColors.mist), 7)
        val scroll = ScrollView(this).apply { addView(fields) }
        area.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = liveDp(8) })
        buildFields()
        previewStyle(false)
        dialog.setContentView(area)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        val metrics = resources.displayMetrics
        dialog.window?.setLayout((metrics.widthPixels - liveDp(16)).coerceAtMost(liveDp(640)),
            (metrics.heightPixels * .90).toInt())
    }

    private fun buildFields() = with(activity) {
        fields.removeAllViews()
        slider("Yazı boyutu", style.size, 14, 60, " sp") { style.copy(size = it) }
        fields.liveAdd(liveButton("Yazı rengi", style.textColor) { color("Yazı rengi", style.textColor) { style.copy(textColor = it) } }, 6)
        fields.liveAdd(liveButton("Yazı tipi · " + style.font.label, LiveColors.lavender) {
            val options = CaptionFont.entries
            choose("Yazı tipi", options.map(CaptionFont::label), options.indexOf(style.font)) { style.copy(font = options[it]) }
        }, 6)
        toggle("Yazı kalınlığı", style.bold) { style.copy(bold = it) }
        toggle("Yazı kenarlığı", style.outline) { style.copy(outline = it) }
        toggle("Yazı gölgesi", style.shadow) { style.copy(shadow = it) }
        slider("Satır aralığı", style.lineSpacing, 0, 14, " dp") { style.copy(lineSpacing = it) }
        fields.liveAdd(liveButton("Metin hizalama · " + style.alignment.label, LiveColors.lavender) {
            val values = CaptionAlignment.entries
            choose("Metin hizalama", values.map(CaptionAlignment::label), values.indexOf(style.alignment)) {
                style.copy(alignment = values[it])
            }
        }, 6)
        fields.liveAdd(liveButton("Altyazı konumu", LiveColors.lavender) {
            choose("Altyazı konumu", listOf("Üst", "Orta", "Alt"), -1) {
                style.copy(x = .50f, y = listOf(.18f, .50f, .80f)[it])
            }
        }, 6)
        toggle("Altyazı arka planını göster", style.panelEnabled) { style.copy(panelEnabled = it) }
        fields.liveAdd(liveButton("Altyazı arka plan rengi", LiveColors.pink) {
            color("Altyazı arka plan rengi", style.panelColor) { style.copy(panelColor = it) }
        }, 6)
        slider("Arka plan saydamlığı", style.transparency, 0, 100, "%") { style.copy(transparency = it) }
        fields.liveAdd(liveButton("Tam ekran arka plan rengi", LiveColors.aqua) {
            color("Tam ekran arka plan rengi", style.screenColor) { style.copy(screenColor = it) }
        }, 6)
        toggle("Otomatik okunabilirlik süresi", style.autoDuration) { style.copy(autoDuration = it) }
        slider("Sabit altyazı süresi", style.durationMs / 100, 10, 100, " sn", decimal = true) {
            style.copy(durationMs = it * 100)
        }
        toggle("İngilizce metni göster", style.showEnglish) { style.copy(showEnglish = it) }
        toggle("Doğrulanan karakter adını göster", style.showSpeaker) { style.copy(showSpeaker = it) }
        toggle("Karakter adlarını renklendir", style.speakerColors) { style.copy(speakerColors = it) }
        slider("Maksimum Türkçe satır sayısı", style.maxLines, 1, 5, "") { style.copy(maxLines = it) }
        fields.liveAdd(liveButton("Varsayılana Döndür", LiveColors.peach) { apply(CaptionStyle(), true) }, 12)
    }

    private fun toggle(text: String, saved: Boolean, update: (Boolean) -> CaptionStyle) {
        fields.liveAdd(Switch(activity).apply {
            this.text = text
            setTextColor(LiveColors.white)
            minHeight = activity.liveDp(48)
            isChecked = saved
            setOnCheckedChangeListener { _, checked -> apply(update(checked)) }
        }, 3)
    }

    private fun slider(text: String, value: Int, minimum: Int, maximum: Int, suffix: String,
        decimal: Boolean = false, update: (Int) -> CaptionStyle,
    ) = with(activity) {
        fun label(number: Int) = text + " · " + (if (decimal) String.format(Locale.forLanguageTag("tr"), "%.1f", number / 10f)
            else number.toString()) + suffix
        val heading = liveText(label(value), 13, LiveColors.white, true)
        fields.liveAdd(heading, 12)
        fields.liveAdd(SeekBar(this).apply {
            max = maximum - minimum
            progress = value - minimum
            contentDescription = text
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val value = minimum + progress
                    heading.text = label(value)
                    apply(update(value))
                }
            })
        })
    }

    private fun choose(title: String, options: List<String>, selected: Int, update: (Int) -> CaptionStyle) {
        AlertDialog.Builder(activity).setTitle(title).setSingleChoiceItems(options.toTypedArray(), selected) { picker, which ->
            apply(update(which), true)
            picker.dismiss()
        }.setNegativeButton("Kapat", null).show()
    }

    private fun color(title: String, current: Int, update: (Int) -> CaptionStyle) = with(activity) {
        val sheet = liveColumn().apply { setPadding(liveDp(16), liveDp(8), liveDp(16), liveDp(8)) }
        val text = EditText(this).apply {
            hint = "#RRGGBB"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setText(String.format(Locale.ROOT, "#%06X", current and 0xFFFFFF))
        }
        val picker = AlertDialog.Builder(this).setTitle(title).setView(sheet).setPositiveButton("Uygula", null)
            .setNegativeButton("Kapat", null).create()
        val presets = listOf(Color.WHITE, Color.BLACK, LiveColors.aqua, LiveColors.pink, LiveColors.lavender,
            LiveColors.peach, 0xFFEAF779.toInt(), 0xFF508BFF.toInt())
        presets.chunked(4).forEach { colors ->
            sheet.liveAdd(liveRow().apply {
                colors.forEach { shade ->
                    liveWeight(liveButton("●", shade, true) {
                        apply(update(shade))
                        picker.dismiss()
                    }.apply { contentDescription = String.format(Locale.ROOT, "Renk #%06X", shade and 0xFFFFFF) },
                        if (childCount == 0) 0 else 5)
                }
            }, 5)
        }
        sheet.liveAdd(text, 7)
        picker.show()
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val code = text.text.toString().trim().removePrefix("#")
            val value = code.takeIf { it.length == 6 }?.toIntOrNull(16)
            if (value == null) text.error = "6 haneli RGB rengi gir."
            else {
                apply(update(value or 0xFF000000.toInt()))
                picker.dismiss()
            }
        }
    }

    private fun apply(value: CaptionStyle, rebuild: Boolean = false) {
        style = value
        if (rebuild) buildFields()
        previewStyle(true)
    }

    private fun previewStyle(commit: Boolean) {
        preview.setBackgroundColor(style.screenColor)
        preview.show(style, sample)
        if (commit) change(style)
    }
}
