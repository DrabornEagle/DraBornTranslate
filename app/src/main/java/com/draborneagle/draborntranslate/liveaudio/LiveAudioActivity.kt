// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.draborneagle.draborntranslate.GtaMissionSearchLanguage
import com.draborneagle.draborntranslate.GtaMissionStore
import java.util.Locale

class LiveAudioActivity : Activity() {
    private lateinit var settings: LiveSettings
    private lateinit var style: CaptionStyle
    private lateinit var root: FrameLayout
    private lateinit var canvas: CaptionCanvas
    private val main = Handler(Looper.getMainLooper())
    private val observer: (LiveState) -> Unit = ::render
    private var fullscreen = false
    private var diagnostics = false
    private var active = false
    private var pendingPermissionAction: String? = null
    private var hud: LinearLayout? = null
    private var wave: MicWave? = null
    private var status: TextView? = null
    private var meter: TextView? = null
    private var quality: TextView? = null
    private var delay: TextView? = null
    private var notes: TextView? = null
    private var mission: TextView? = null
    private var tech: TextView? = null
    private var pause: Button? = null
    private var go: Button? = null
    private var calibrate: Button? = null
    private var missionButton: Button? = null
    private var previousStatus: LiveStatus? = null
    private var modeButtons = mapOf<LiveMode, Button>()
    private val fade = Runnable { hud?.visibility = View.GONE }
    private val expire = Runnable {
        if (active && ::canvas.isInitialized) canvas.show(style, LiveSession.visible(LiveSession.value))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = LiveSettings(this)
        style = settings.caption()
        fullscreen = savedInstanceState?.getBoolean("fullscreen") == true
        diagnostics = savedInstanceState?.getBoolean("diagnostics") == true
        pendingPermissionAction = savedInstanceState?.getString("permissionAction")
        build()
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("fullscreen", fullscreen)
        state.putBoolean("diagnostics", diagnostics)
        state.putString("permissionAction", pendingPermissionAction)
        super.onSaveInstanceState(state)
    }

    override fun onStart() {
        super.onStart()
        active = true
        style = settings.caption()
        LiveSession.observe(observer)
    }

    override fun onResume() {
        super.onResume()
        systemBars()
        if (::canvas.isInitialized) render(LiveSession.value)
    }

    override fun onStop() {
        active = false
        LiveSession.remove(observer)
        main.removeCallbacksAndMessages(null)
        super.onStop()
    }

    @Deprecated("Activity back navigation")
    override fun onBackPressed() {
        if (fullscreen) showFullscreen(false) else super.onBackPressed()
    }

    private fun showFullscreen(value: Boolean) {
        fullscreen = value
        build()
    }

    private fun build() {
        main.removeCallbacksAndMessages(null)
        modeButtons = emptyMap()
        status = null
        meter = null
        quality = null
        delay = null
        notes = null
        mission = null
        tech = null
        wave = null
        calibrate = null
        missionButton = null
        previousStatus = null
        root = FrameLayout(this)
        canvas = CaptionCanvas(this, ::moveCaption) { if (fullscreen) revealControls() else showFullscreen(true) }
        if (fullscreen) fullLayout() else mainLayout()
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val kind = if (fullscreen) WindowInsets.Type.displayCutout()
                    else WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                val bounds = insets.getInsets(kind)
                view.setPadding(bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
            insets
        }
        setContentView(root)
        systemBars()
        render(LiveSession.value)
    }

    private fun fullLayout() {
        root.setBackgroundColor(style.screenColor)
        root.addView(canvas, FrameLayout.LayoutParams(-1, -1))
        val controls = liveRow().apply { setPadding(liveDp(10), liveDp(10), liveDp(10), liveDp(10)) }
        controls.liveWeight(liveButton("‹ Çık", LiveColors.aqua) { showFullscreen(false) })
        controls.liveWeight(liveButton("Başlat", LiveColors.pink, true) { toggle() }.also { go = it }, 6)
        controls.liveWeight(liveButton("Duraklat", LiveColors.lavender) { togglePause() }.also { pause = it }, 6)
        controls.liveWeight(liveButton("Altyazı", LiveColors.aqua) { showCaptionSettings() }, 6)
        root.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        hud = controls
        revealControls()
    }

    private fun mainLayout() {
        hud = null
        root.background = liveGradient(intArrayOf(0xFF201730.toInt(), LiveColors.ink, 0xFF101F31.toInt()), 0)
        val page = liveColumn()
        val header = liveRow().apply {
            setPadding(liveDp(12), liveDp(5), liveDp(12), liveDp(5))
            addView(liveButton("‹", LiveColors.aqua) { finish() }.apply { contentDescription = "Geri"; textSize = 23f },
                LinearLayout.LayoutParams(liveDp(48), -2))
            addView(liveText("Canlı Ses Çevirisi", 21, LiveColors.white, true), LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = liveDp(11)
            })
            addView(liveButton("?", LiveColors.mist) { help() }.apply { contentDescription = "Nasıl kullanılır?" },
                LinearLayout.LayoutParams(liveDp(48), -2))
        }
        page.liveAdd(header)
        val content = liveColumn().apply { setPadding(liveDp(14), liveDp(5), liveDp(14), liveDp(24)) }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))

        val monitor = liveColumn().apply {
            background = liveGradient(intArrayOf(0xFF2F1E45.toInt(), 0xFF18182F.toInt(), 0xFF142E3A.toInt()))
            setPadding(liveDp(13), liveDp(13), liveDp(13), liveDp(12))
        }
        val top = liveRow().apply {
            addView(liveText("Mikrofon", 15, LiveColors.white, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(liveText("Hazır", 13, LiveColors.aqua, true).also { status = it })
        }
        monitor.liveAdd(top)
        monitor.addView(MicWave(this).also { wave = it }, LinearLayout.LayoutParams(-1, liveDp(43)))
        monitor.liveAdd(liveRow().apply {
            addView(liveText("Ses seviyesi · —", 12, LiveColors.mist).also { meter = it },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(liveText("Gecikme · —", 12, LiveColors.mist).also { delay = it })
        }, 4)
        monitor.liveAdd(liveText("", 13, LiveColors.aqua).also { quality = it }, 8)
        monitor.liveAdd(liveText("", 13, LiveColors.peach).also { notes = it }, 6)
        monitor.liveAdd(liveText("", 13, LiveColors.lavender, true).also { mission = it }, 6)
        content.liveAdd(monitor)

        val subtitleArea = FrameLayout(this).apply {
            background = pill(0xFF100E1D.toInt(), 18, LiveColors.edge)
            addView(canvas, FrameLayout.LayoutParams(-1, -1))
        }
        content.addView(subtitleArea, LinearLayout.LayoutParams(-1, liveDp(135)).apply { topMargin = liveDp(10) })
        content.liveAdd(liveRow().apply {
            liveWeight(liveButton("Canlı Çeviriyi Başlat", LiveColors.pink, true) { toggle() }.also { go = it })
            liveWeight(liveButton("Duraklat", LiveColors.aqua) { togglePause() }.also { pause = it }, 7)
        }, 10)
        content.liveAdd(liveRow().apply {
            liveWeight(liveButton("Mikrofonu Kalibre Et", LiveColors.lavender) { launch(LiveAudioService.CALIBRATE) }
                .also { calibrate = it })
            liveWeight(liveButton("Tam Ekran", LiveColors.aqua) { showFullscreen(true) }, 7)
        }, 7)
        content.liveAdd(liveText("Çeviri modu", 15, LiveColors.white, true), 17)
        content.liveAdd(liveRow().apply {
            modeButtons = LiveMode.entries.associateWith { mode ->
                liveButton(mode.label, mode.color) {
                    if (settings.options().mode != mode) {
                        settings.setMode(mode)
                        refreshModes()
                        if (LiveSession.value.status in activeStatuses) requestService(LiveAudioService.RESTART, true)
                    }
                }.also { liveWeight(it, if (childCount == 0) 0 else 6) }
            }
        }, 7)
        content.liveAdd(liveRow().apply {
            liveWeight(liveButton("Altyazı Ayarları", LiveColors.pink) { showCaptionSettings() })
            liveWeight(liveButton("Çeviri Ayarları", LiveColors.aqua) { translationSettings() }, 7)
        }, 13)
        content.liveAdd(liveRow().apply {
            liveWeight(liveButton("Konuşma Geçmişi", LiveColors.lavender) {
                startActivity(Intent(this@LiveAudioActivity, LiveHistoryActivity::class.java))
            })
            liveWeight(liveButton("Yapay Zekâ Modelleri", LiveColors.peach) { models() }, 7)
        }, 7)
        content.liveAdd(liveButton("Otomatik Görev Algılama", LiveColors.lavender) { missionSettings() }
            .also { missionButton = it }, 7)
        content.liveAdd(liveButton(if (diagnostics) "Teknik bilgileri gizle" else "Teknik bilgileri göster", LiveColors.mist) {
            diagnostics = !diagnostics
            build()
        }, 7)
        tech = liveText("", 12, LiveColors.mist).also { content.liveAdd(it, 8) }
        refreshModes()
    }

    private fun refreshModes() {
        val selected = settings.options().mode
        modeButtons.forEach { (mode, button) ->
            val active = mode == selected
            button.isSelected = active
            paintLiveButton(button, mode.color, active)
        }
    }

    private fun render(state: LiveState) {
        if (!::canvas.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        val busy = state.status in activeStatuses || state.status == LiveStatus.CALIBRATING || state.status == LiveStatus.PAUSED
        if (previousStatus != state.status) {
            status?.text = state.status.label
            go?.text = if (fullscreen) { if (busy) "Durdur" else "Başlat" }
                else if (busy) "Canlı Çeviriyi Durdur" else "Canlı Çeviriyi Başlat"
            pause?.text = if (state.status == LiveStatus.PAUSED) "Devam Et" else "Duraklat"
            pause?.isEnabled = busy && state.status != LiveStatus.CALIBRATING
            pause?.alpha = if (pause?.isEnabled == true) 1f else .50f
            calibrate?.isEnabled = !busy
            calibrate?.alpha = if (busy) .50f else 1f
            previousStatus = state.status
        }
        if (state.status == LiveStatus.LISTENING) status?.text = if (state.voice) "Konuşma algılandı" else state.status.label
        wave?.setSignal(state.rmsDb, state.voice, state.clipped)
        meter?.text = if (state.rmsDb > -90f) "Ses seviyesi · " + state.rmsDb.toInt() + " dBFS" else "Ses seviyesi · —"
        delay?.text = state.fromEndMs?.let { "Son altyazı · " + it.coerceAtLeast(0) + " ms" } ?: "Son altyazı · —"
        val qualityText = if (state.clipped) "Mikrofon sesi çok yüksek." else state.quality
        quality?.let { it.text = qualityText; it.visibility = if (qualityText.isEmpty()) View.GONE else View.VISIBLE }
        notes?.let { it.text = state.note; it.visibility = if (state.note.isEmpty()) View.GONE else View.VISIBLE }
        val stage = listOfNotNull(state.mission, state.missionEnglish, state.scene).distinct().joinToString(" · ")
        mission?.let { it.text = stage; it.visibility = if (stage.isBlank()) View.GONE else View.VISIBLE }
        missionButton?.isSelected = settings.options().automaticMission
        if (diagnostics) tech?.text = buildList {
            if (state.activeModel.isNotBlank()) add(state.activeModel)
            if (state.activeTranslation.isNotBlank()) add("Çeviri motoru · " + state.activeTranslation)
            if (state.source.isNotBlank()) add(state.source)
            state.onsetMs?.let { add("Konuşma algılama · " + it + " ms") }
            state.firstPartialMs?.let { add("İlk İngilizce metin · " + it + " ms") }
            state.fromStartMs?.let { add("Konuşma başından · " + it + " ms") }
            state.fromEndMs?.let { add("İfade sonundan · " + it + " ms") }
            state.archiveMs?.let { add("Arşiv sorgusu · " + it + " ms") }
            state.inferenceMs?.let { add("Türkçe çeviri · " + it + " ms") }
            add("Algılanan ifadeler · " + state.recognized)
            add("Düşük güvenli ifadeler · " + state.filtered)
            add("Atlanan gecikmiş ifadeler · " + state.skipped)
            add("Kaybolan ses bloğu · " + state.lostFrames)
            if (state.thermal.isNotBlank()) add("Termal durum · " + state.thermal)
            if (state.stableEnglish.isNotBlank()) add(state.stableEnglish)
        }.joinToString("\n")
        canvas.show(style, LiveSession.visible(state, now))
        main.removeCallbacks(expire)
        if (state.visibleUntil > now) main.postDelayed(expire, state.visibleUntil - now)
    }

    private fun moveCaption(x: Float, y: Float, commit: Boolean) {
        style = style.copy(x = x, y = y)
        if (commit) settings.saveCaption(style)
        canvas.show(style, LiveSession.visible(LiveSession.value))
    }

    private fun revealControls() {
        hud?.visibility = View.VISIBLE
        main.removeCallbacks(fade)
        main.postDelayed(fade, 4800)
    }

    @Suppress("DEPRECATION")
    private fun systemBars() {
        if (fullscreen) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (fullscreen) controller.hide(WindowInsets.Type.systemBars()) else controller.show(WindowInsets.Type.systemBars())
            }
        } else window.decorView.systemUiVisibility = if (fullscreen) {
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else 0
        root.requestApplyInsets()
    }

    private fun toggle() {
        val status = LiveSession.value.status
        if (status in activeStatuses || status == LiveStatus.PAUSED || status == LiveStatus.CALIBRATING) {
            requestService(LiveAudioService.STOP, false)
        } else launch(LiveAudioService.START)
    }

    private fun togglePause() {
        if (LiveSession.value.status == LiveStatus.PAUSED) launch(LiveAudioService.RESUME)
        else requestService(LiveAudioService.PAUSE, false)
    }

    private fun launch(action: String) {
        if (action != LiveAudioService.CALIBRATE && LiveModels.choose(this, settings.options()) == null) {
            AlertDialog.Builder(this).setTitle("Konuşma modeli gerekli")
                .setMessage("Moonshine konuşma modeli açılamadı. Yapay Zekâ Modelleri ekranından cihaz uyumluluğunu kontrol et.")
                .setPositiveButton("Yapay Zekâ Modelleri") { _, _ -> models() }
                .setNegativeButton("Geri", null).show()
            return
        }
        val permissions = buildList {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (permissions.isNotEmpty()) {
            pendingPermissionAction = action
            requestPermissions(permissions.toTypedArray(), 718)
            return
        }
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            AlertDialog.Builder(this).setTitle("Canlı çeviri bildirimi")
                .setMessage("Canlı oturumu bildirimden durdurabilmek için DraBornTranslate bildirimlerini aç.")
                .setPositiveButton("Bildirim ayarları") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }.setNegativeButton("Geri", null).show()
            return
        }
        requestService(action, true)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 718) return
        val action = pendingPermissionAction
        pendingPermissionAction = null
        if (action != null && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
            root.post { if (active) launch(action) }
        else AlertDialog.Builder(this).setTitle("İzin gerekli").setMessage(
            "Canlı ses için mikrofon iznini, oturumu bildirimden durdurmak için bildirim iznini aç.")
            .setPositiveButton("Uygulama ayarları") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + packageName)))
            }.setNegativeButton("Kapat", null).show()
    }

    private fun requestService(action: String, foreground: Boolean) {
        val intent = Intent(this, LiveAudioService::class.java).setAction(action)
        runCatching { if (foreground) startForegroundService(intent) else startService(intent) }.onFailure {
            AlertDialog.Builder(this).setTitle("Mikrofon başlatılamadı")
                .setMessage("Canlı Ses Çevirisi ekranı açıkken yeniden dene.").setPositiveButton("Tamam", null).show()
        }
        if (fullscreen) revealControls()
    }

    private fun models() { startActivity(Intent(this, LiveModelsActivity::class.java)) }

    private fun translationSettings() {
        val options = settings.options()
        val choices = NoiseProfile.entries
        AlertDialog.Builder(this).setTitle("Ses temizleme").setSingleChoiceItems(
            choices.map(NoiseProfile::label).toTypedArray(), choices.indexOf(options.noise),
        ) { dialog, which ->
            settings.setNoise(choices[which])
            dialog.dismiss()
            if (LiveSession.value.status in activeStatuses) requestService(LiveAudioService.RESTART, true)
        }.setNegativeButton("Kapat", null).show()
    }

    private fun missionSettings() {
        val opts = settings.options()
        val fields = liveColumn().apply { setPadding(liveDp(18), liveDp(10), liveDp(18), liveDp(8)) }
        fields.liveAdd(Switch(this).apply {
            text = "Otomatik Görev Algılama"
            isChecked = opts.automaticMission
            setOnCheckedChangeListener { _, checked -> settings.setAutoMission(checked) }
        })
        fields.liveAdd(liveText("Görev, birbiriyle tutarlı replikler duyulduğunda görünür.", 13, LiveColors.mist), 8)
        AlertDialog.Builder(this).setTitle("Görev bağlamı").setView(fields)
            .setNeutralButton(if (opts.manualMission == null) "Görev seç" else "Görevi değiştir") { _, _ -> chooseMission() }
            .setNegativeButton(if (opts.manualMission == null) "Kapat" else "Seçimi kaldır") { _, _ ->
                if (opts.manualMission != null) settings.setManualMission(null)
            }.show()
    }

    private fun chooseMission() {
        Thread({
            val catalog = runCatching { GtaMissionStore.catalog(applicationContext) }.getOrNull()
            runOnUiThread {
                if (!active || isFinishing) return@runOnUiThread
                if (catalog == null) {
                    AlertDialog.Builder(this).setMessage("GTA 6 görev paketi henüz hazır değil.")
                        .setPositiveButton("Tamam", null).show()
                    return@runOnUiThread
                }
                val body = liveColumn().apply { setPadding(liveDp(12), 0, liveDp(12), liveDp(12)) }
                val search = EditText(this).apply { hint = "Görev adı · Türkçe / English"; isSingleLine = true }
                body.liveAdd(search)
                val list = liveColumn()
                body.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, liveDp(340)))
                val dialog = AlertDialog.Builder(this).setTitle("Aktif görevi seç").setView(body)
                    .setNegativeButton("Kapat", null).create()
                fun load(query: String) {
                    list.removeAllViews()
                    val matches = (catalog.search(query, GtaMissionSearchLanguage.TURKISH) +
                        catalog.search(query, GtaMissionSearchLanguage.ENGLISH)).distinctBy { it.id }.take(70)
                    matches.forEach { item ->
                        list.liveAdd(liveButton(item.nameIn(GtaMissionSearchLanguage.TURKISH), LiveColors.lavender,
                            settings.options().manualMission == item.id) {
                            settings.setManualMission(item.id)
                            dialog.dismiss()
                        }, 4)
                    }
                }
                search.addTextChangedListener(onText(::load))
                load("")
                dialog.show()
            }
        }, "DraBorn-live-mission-list").start()
    }

    private fun showCaptionSettings() {
        CaptionSettingsDialog(this, style) { update ->
            style = update
            settings.saveCaption(update)
            if (fullscreen) root.setBackgroundColor(style.screenColor)
            canvas.show(style, LiveSession.visible(LiveSession.value))
        }.show()
    }

    private fun help() {
        AlertDialog.Builder(this).setTitle("Portal ile altyazı")
            .setMessage("Portal’ın hoparlörünü aç. Telefonu Portal’a yaklaştır ve mikrofonunu açık bırak. " +
                "İlk kullanımda konuşma modelini indir ve Mikrofonu Kalibre Et seçeneğini kullan. " +
                "Tam Ekran’da altyazıyı sürükleyebilir, ekrana dokunarak kontrolleri açabilirsin.")
            .setPositiveButton("Tamam", null).show()
    }

    companion object {
        private val activeStatuses = setOf(LiveStatus.STARTING, LiveStatus.LISTENING, LiveStatus.INTERRUPTED)
    }
}

internal fun onText(change: (String) -> Unit) = object : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { change(s.toString()) }
    override fun afterTextChanged(s: Editable?) = Unit
}
