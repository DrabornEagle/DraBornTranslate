// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.Executors

internal class CaptureClipRegionEditor(
    private val activity: Activity,
    private val capture: SavedCapture,
    private val atMs: Long,
) {
    private val dialog = Dialog(activity)
    private val saved = CaptureClipStore.configuration(activity, capture).options
    private val draft = saved.areas.toMutableMap()
    private var active = ClipArea.SUBTITLE
    private var bitmap: Bitmap? = null
    private val chips = mutableListOf<Button>()
    private val selectionStatus = activity.copy("", 13, Palette.mint, true)
    private val loading = activity.copy("Klip karesi hazırlanıyor…", 13, Palette.quiet)
    private val areaView = FocusCanvas(activity, onSelect = { box ->
        if (bitmap != null) {
            draft[active] = box
            areaViewSelectionChanged()
        }
    })
    private val audio: CheckBox = CheckBox(activity).apply {
        text = "Klip sesini de çevir"
        setTextColor(Palette.white)
        buttonTintList = ColorStateList.valueOf(Palette.mint)
        isChecked = saved.audio
        minHeight = activity.dp(46)
        setOnCheckedChangeListener { _, _ -> refreshControls() }
    }
    private val clear = activity.press("Bu alanı kaldır") {
        draft.remove(active)
        refreshControls()
    }
    private val apply: Button = activity.press("Bu alanlarla yeniden çevir", Palette.mint) {
        CaptureClipStore.retranslate(activity, capture, ClipOptions(draft.toMap(), audio.isChecked))
        dialog.dismiss()
    }

    fun show(): Dialog {
        val content = activity.stack().apply {
            background = activity.blend(0xff27354d.toInt(), 0xff211a36.toInt(), 25)
            setPadding(activity.dp(14), activity.dp(13), activity.dp(14), activity.dp(11))
            addView(activity.copy("Çevrilecek alanları seç", 21, Palette.white, true).apply { isAccessibilityHeading = true })
            addBelow(activity.copy("Bir alan türü seç ve videodaki yazının çevresine kutu çiz.", 13), 3)
            addBelow(activity.row().apply {
                ClipArea.entries.forEachIndexed { index, area ->
                    val chip = activity.press(area.label) {
                        active = area
                        refreshControls()
                    }.apply { textSize = 12f }
                    chips += chip
                    addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (index < ClipArea.entries.lastIndex) marginEnd = activity.dp(5)
                    })
                }
            }, 8)
            val width = (activity.resources.configuration.screenWidthDp - 54).coerceIn(210, 500)
            addView(FrameLayout(activity).apply {
                background = activity.filled(0xff101525.toInt(), 14, Palette.border)
                clipToOutline = true
                addView(areaView.apply {
                    contentDescription = "Klip karesi. Alan seçmek için sürükle."
                }, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, activity.dp((width * 9 / 16).coerceIn(124, 248))).apply {
                topMargin = activity.dp(8)
            })
            addBelow(loading, 5)
            addBelow(selectionStatus, 3)
            addBelow(activity.row().apply {
                addView(activity.press("Hazır alanı kullan") {
                    draft[active] = active.preset
                    refreshControls()
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = activity.dp(6) })
                addView(clear, LinearLayout.LayoutParams(0, -2, 1f))
            }, 5)
            addBelow(audio, 4)
            addBelow(apply, 5)
            addBelow(activity.press("Vazgeç") { dialog.dismiss() }, 4)
        }
        dialog.setContentView(ScrollView(activity).apply {
            isFillViewport = false
            addView(content)
        })
        dialog.setOnDismissListener {
            areaView.show(1, 1, null, emptyList())
            bitmap?.recycle()
            bitmap = null
        }
        refreshControls()
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(.72f)
            setLayout(activity.dp((activity.resources.configuration.screenWidthDp - 22).coerceIn(245, 546)),
                WindowManager.LayoutParams.WRAP_CONTENT)
        }
        disk.execute {
            val frame = runCatching { CaptureInbox.load(activity, capture, atMs) }.getOrNull()
            activity.runOnUiThread {
                if (activity.isDestroyed || !dialog.isShowing) {
                    frame?.bitmap?.recycle()
                    return@runOnUiThread
                }
                if (frame == null) {
                    loading.text = "Bu kare açılamadı. Videoda başka bir ana gidip yeniden açabilirsin."
                } else {
                    bitmap = frame.bitmap
                    areaView.show(frame.bitmap.width, frame.bitmap.height, frame.bitmap, emptyList())
                    loading.text = "${clipTime(frame.timeMs)} · Seçilen alanlar klibin tamamında kullanılır."
                }
                refreshControls()
            }
        }
        return dialog
    }

    private fun areaViewSelectionChanged() = refreshControls()

    private fun refreshControls() {
        val region = draft[active]
        areaView.select(region)
        selectionStatus.text = if (region != null) "${active.label} alanı seçili" else "${active.label} alanı eklenmedi"
        clear.isEnabled = region != null
        apply.isEnabled = audio.isChecked || draft.isNotEmpty()
        chips.forEachIndexed { index, chip ->
            val area = ClipArea.entries[index]
            chip.isSelected = area == active
            chip.text = area.label
            chip.contentDescription = area.label + if (draft.containsKey(area)) ", alan seçili" else ", alan eklenmedi"
            chip.setTextColor(if (chip.isSelected) Palette.background else Palette.white)
            chip.background = activity.filled(if (chip.isSelected) Palette.purple else Palette.surface, 13, Palette.border)
        }
    }

    private companion object {
        val disk = Executors.newSingleThreadExecutor()
    }
}
