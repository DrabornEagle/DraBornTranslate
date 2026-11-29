// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class LiveHistoryActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var search: EditText
    private var until = 75
    private var generation = 0
    private var newest = 0L
    private var ready = false
    private val refresh = Runnable { load() }
    private val observer: (LiveState) -> Unit = { state ->
        val now = state.caption?.wallTime
        if (now != null && now > newest) {
            newest = now
            ui.removeCallbacks(refresh)
            ui.postDelayed(refresh, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (body, scroller) = livePage("Konuşma Geçmişi")
        scroll = scroller
        val preferences = LiveSettings(this)
        body.liveAdd(Switch(this).apply {
            text = "Geçmişi kaydet"
            setTextColor(LiveColors.white)
            minHeight = liveDp(46)
            isChecked = preferences.options().saveHistory
            setOnCheckedChangeListener { _, selected -> preferences.setHistory(selected) }
        })
        search = EditText(this).apply {
            hint = "Konuşma, karakter veya görev ara"
            isSingleLine = true
            setTextColor(LiveColors.white)
            setHintTextColor(LiveColors.mist)
            setPadding(liveDp(13), liveDp(8), liveDp(13), liveDp(8))
            background = pill(LiveColors.card, 14, LiveColors.edge)
            addTextChangedListener(onText {
                until = 75
                ui.removeCallbacks(refresh)
                ui.postDelayed(refresh, 200)
            })
        }
        body.liveAdd(search, 5)
        body.liveAdd(liveRow().apply {
            liveWeight(liveButton("TXT", LiveColors.aqua) { export(false) })
            liveWeight(liveButton("SRT", LiveColors.lavender) { export(true) }, 6)
            liveWeight(liveButton("Temizle", LiveColors.peach) { clear() }, 6)
        }, 8)
        messages = liveColumn()
        body.liveAdd(messages, 7)
    }

    override fun onStart() {
        super.onStart()
        ready = true
        LiveSession.observe(observer)
        load()
    }

    override fun onStop() {
        ready = false
        LiveSession.remove(observer)
        ui.removeCallbacks(refresh)
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdown()
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun load(scrollNewest: Boolean = false) {
        val id = ++generation
        val query = search.text.toString().trim()
        val count = until
        val wasAtBottom = !scroll.canScrollVertically(1) && scroll.scrollY > 0
        worker.execute {
            val entries = runCatching { LiveHistory(this).use { it.recent(query, 0, count + 1) } }
            ui.post {
                if (!ready || id != generation || isFinishing) return@post
                messages.removeAllViews()
                entries.onFailure { messages.liveAdd(liveText("Geçmiş açılamadı.", 13, LiveColors.peach), 12) }
                entries.onSuccess { values ->
                    if (values.isEmpty()) {
                        messages.liveAdd(liveText(if (query.isBlank()) "Kaydedilmiş konuşma yok." else "Eşleşen konuşma yok.",
                            14, LiveColors.mist), 13)
                    }
                    if (values.size > count) messages.liveAdd(liveButton("Daha eski konuşmaları yükle", LiveColors.mist) {
                        until += 75
                        load()
                    }, 6)
                    values.take(count).asReversed().forEach { messages.liveAdd(bubble(it), 7) }
                    if (scrollNewest || wasAtBottom) scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                }
            }
        }
    }

    private fun bubble(item: LiveHistory.Entry): LinearLayout {
        val cue = item.cue
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.forLanguageTag("tr"))
            .format(Date(cue.wallTime))
        val from = if (cue.archived) "GTA 6 arşivi" else "Canlı çeviri"
        return liveColumn().apply {
            background = liveGradient(intArrayOf(0xFF2A1D3F.toInt(), 0xFF212339.toInt()), 16)
            setPadding(liveDp(12), liveDp(11), liveDp(12), liveDp(10))
            val heading = liveRow()
            if (cue.portrait != null) {
                val file = cue.portrait
                val art = runCatching { assets.open(file).use(BitmapFactory::decodeStream) }.getOrNull()
                if (art != null) heading.addView(ImageView(this@LiveHistoryActivity).apply {
                    setImageBitmap(art)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = pill(LiveColors.ink, 18)
                    clipToOutline = true
                    contentDescription = cue.speaker
                }, LinearLayout.LayoutParams(liveDp(38), liveDp(38)).apply { marginEnd = liveDp(8) })
            }
            val meta = liveColumn().apply {
                cue.speaker?.let { liveAdd(liveText(it, 15, LiveColors.pink, true)) }
                liveAdd(liveText(time + " · " + from, 11, LiveColors.mist), 3)
                val mission = listOfNotNull(cue.mission, cue.missionEnglish, cue.scene).distinct().joinToString(" · ")
                if (mission.isNotBlank()) liveAdd(liveText(mission, 11, LiveColors.lavender), 4)
            }
            heading.addView(meta, LinearLayout.LayoutParams(0, -2, 1f))
            heading.addView(liveButton("⋯", LiveColors.aqua) { actions(item) }.apply {
                textSize = 18f
                contentDescription = "Konuşma seçenekleri"
            }, LinearLayout.LayoutParams(liveDp(44), -2))
            liveAdd(heading)
            liveAdd(liveText(cue.turkish, 17, LiveColors.white, true), 6)
            liveAdd(liveText(cue.english, 13, LiveColors.mist), 5)
            setOnLongClickListener { actions(item); true }
        }
    }

    private fun actions(item: LiveHistory.Entry) {
        AlertDialog.Builder(this).setTitle("Konuşma").setItems(arrayOf("Kopyala", "Sil")) { _, choice ->
            if (choice == 0) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Konuşma",
                    item.cue.turkish + "\n" + item.cue.english))
                Toast.makeText(this, "Konuşma kopyalandı.", Toast.LENGTH_SHORT).show()
            } else mutate { it.delete(item.id) }
        }.show()
    }

    private fun clear() {
        AlertDialog.Builder(this).setTitle("Tüm geçmiş silinsin mi?")
            .setPositiveButton("Geçmişi temizle") { _, _ -> mutate(LiveHistory::clear) }
            .setNegativeButton("Vazgeç", null).show()
    }

    private fun mutate(operation: (LiveHistory) -> Unit) {
        worker.execute {
            val deleted = runCatching { LiveHistory(this).use(operation) }
            ui.post {
                if (isFinishing) return@post
                if (deleted.isFailure) Toast.makeText(this, "Geçmiş değiştirilemedi.", Toast.LENGTH_SHORT).show()
                if (ready) load()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun export(srt: Boolean) {
        val file = if (srt) "DraBornTranslate-Altyazilar.srt" else "DraBornTranslate-Konusmalar.txt"
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (srt) "application/x-subrip" else "text/plain").putExtra(Intent.EXTRA_TITLE, file),
            if (srt) 720 else 719)
    }

    @Deprecated("Activity document export")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK || requestCode !in 719..720) return
        worker.execute {
            val result = runCatching {
                contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { output ->
                    LiveHistory(this).use { it.write(output, requestCode == 720) }
                } ?: error("Dosya açılamadı.")
            }
            ui.post {
                if (!isFinishing) Toast.makeText(this, if (result.isSuccess) "Konuşmalar dışarı aktarıldı."
                    else "Dışarı aktarma tamamlanamadı.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
