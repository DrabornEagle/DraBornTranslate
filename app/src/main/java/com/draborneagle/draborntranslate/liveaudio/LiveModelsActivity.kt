// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.Locale

class LiveModelsActivity : Activity() {
    private data class ModelRow(val model: SpeechModel, val status: TextView, val bar: ProgressBar,
        val download: Button, val select: Button, val remove: Button)
    private lateinit var settings: LiveSettings
    private lateinit var auto: Button
    private val rows = ArrayList<ModelRow>()
    private val main = Handler(Looper.getMainLooper())
    private val update = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 450)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = LiveSettings(this)
        val (body) = livePage("Yapay Zekâ Modelleri")
        body.liveAdd(liveText("İngilizce tanıma ve Türkçe çeviri hazır. Hy-MT2, bazı doğrulanamayan ifadeler için indirilebilir bir çevrimdışı destek modelidir.",
            13, LiveColors.mist), 4)
        auto = liveButton("Otomatik model seçimi", LiveColors.aqua) { settings.setModel("auto"); render() }
        body.liveAdd(auto, 12)
        for (model in LiveModels.catalog(this)) {
            val card = liveColumn().apply {
                background = pill(LiveColors.card, 18, LiveColors.edge)
                setPadding(liveDp(13), liveDp(12), liveDp(13), liveDp(12))
            }
            card.liveAdd(liveText(model.title, 17, LiveColors.white, true))
            card.liveAdd(liveText(model.description, 13, LiveColors.mist), 6)
            val megabytes = String.format(Locale.forLanguageTag("tr"), "%.1f", model.bytes / 1048576.0)
            card.liveAdd(liveText("Sürüm " + model.version + " · " + megabytes + " MB · Tahmini RAM " + model.ramMb + " MB",
                12, LiveColors.mist), 6)
            val status = liveText("", 12, LiveColors.aqua)
            card.liveAdd(status, 8)
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 100
            card.liveAdd(bar, 2)
            val download = liveButton("İndir", LiveColors.pink, true) {
                LiveModels.download(this, model, replace = LiveModels.available(this, model))
                render()
            }
            val select = liveButton("Kullan", LiveColors.aqua) {
                if (model.kind == "translation") settings.setContextualTranslation(!settings.options().contextualTranslation)
                else settings.setModel(model.id)
                render()
            }
            if (model.assetDirectory != null) download.visibility = View.GONE
            val remove = liveButton("Sil", LiveColors.peach) {
                AlertDialog.Builder(this).setTitle("Modeli sil")
                    .setMessage(model.title + " cihazdan kaldırılacak.")
                    .setPositiveButton("Sil") { _, _ ->
                        if (canModify() && LiveModels.remove(this, model) && settings.options().model == model.id) {
                            settings.setModel("auto")
                        }
                        render()
                    }.setNegativeButton("Vazgeç", null).show()
            }
            if (model.assetDirectory != null) remove.visibility = View.GONE
            card.liveAdd(liveRow().apply { liveWeight(download); liveWeight(select, 5); liveWeight(remove, 5) }, 8)
            body.liveAdd(card, 10)
            rows.add(ModelRow(model, status, bar, download, select, remove))
        }
        body.liveAdd(liveText("Uygulamayla gelen modeller", 16, LiveColors.white, true), 18)
        body.liveAdd(liveText("Silero VAD · Konuşmayı algılar\nTöz-Çevir-1 Q8 · Hızlı çevrimdışı Türkçe\nGTCRN, CED ve Whisper · Zipformer uyumluluk modu",
            13, LiveColors.mist), 7)
        render()
    }

    override fun onStart() { super.onStart(); main.post(update) }
    override fun onStop() { main.removeCallbacks(update); super.onStop() }

    private fun canModify() = LiveSession.value.status in setOf(LiveStatus.IDLE, LiveStatus.ERROR, LiveStatus.PAUSED)

    private fun render() {
        val options = settings.options()
        paintLiveButton(auto, LiveColors.aqua, options.model == "auto")
        auto.isSelected = options.model == "auto"
        for (row in rows) {
            val status = LiveModels.progress(row.model.id)
            val installing = LiveModels.busy(row.model.id)
            val installed = LiveModels.available(this, row.model)
            val supported = LiveModels.compatible(this, row.model)
            row.status.text = when {
                installing -> "İndiriliyor · %" + (status?.percent ?: 0)
                status?.error != null -> status.error
                installed && row.model.assetDirectory != null -> "Uygulamada hazır"
                installed -> "Yüklü · " + row.model.version
                supported -> "Cihazla uyumlu"
                else -> "RAM veya işlemci mimarisi uyumsuz"
            }
            row.bar.visibility = if (installing) View.VISIBLE else View.GONE
            row.bar.progress = status?.percent ?: 0
            row.download.text = if (status?.error != null) "Tekrar dene" else if (installed) "Güncelle" else "İndir"
            row.download.isEnabled = supported && !installing && (!installed || canModify())
            row.select.isEnabled = installed && !installing && supported
            val translation = row.model.kind == "translation"
            row.select.isSelected = if (translation) installed && options.contextualTranslation else options.model == row.model.id
            row.select.text = if (translation) (if (row.select.isSelected) "Devre dışı bırak" else "Etkinleştir") else "Kullan"
            paintLiveButton(row.select, LiveColors.aqua, row.select.isSelected)
            row.remove.isEnabled = installed && !installing && canModify()
            for (button in listOf(row.download, row.select, row.remove)) button.alpha = if (button.isEnabled) 1f else .45f
        }
    }
}
