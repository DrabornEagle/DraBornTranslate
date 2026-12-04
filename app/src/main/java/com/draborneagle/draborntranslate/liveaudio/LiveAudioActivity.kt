// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.draborneagle.draborntranslate.Miami
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.R
import com.draborneagle.draborntranslate.actionRow
import com.draborneagle.draborntranslate.addBelow
import com.draborneagle.draborntranslate.camera.CameraCaptionColors
import com.draborneagle.draborntranslate.copy
import com.draborneagle.draborntranslate.dp
import com.draborneagle.draborntranslate.filled
import com.draborneagle.draborntranslate.miamiChoice
import com.draborneagle.draborntranslate.miamiPanel
import com.draborneagle.draborntranslate.navTile
import com.draborneagle.draborntranslate.press
import com.draborneagle.draborntranslate.row
import com.draborneagle.draborntranslate.scrollColumn
import com.draborneagle.draborntranslate.stack
import com.draborneagle.draborntranslate.titleBar

class LiveAudioActivity : Activity() {
    private val speakers = CameraCaptionColors()
    private lateinit var selection: AudioEngine
    private lateinit var toz: Button
    private lateinit var gta: Button
    private lateinit var startPause: Button
    private lateinit var stop: Button
    private lateinit var status: TextView
    private lateinit var mission: TextView
    private lateinit var translationInfo: TextView
    private lateinit var translated: TextView
    private lateinit var original: TextView
    private lateinit var wave: VoiceWave
    private val observer: (AudioState) -> Unit = ::render

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selection = AudioEngine.selected(this)
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (scroll, content) = scrollColumn()
        val screen = stack().apply {
            addView(titleBar(TITLE, Miami.pink))
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val controls = stack().apply {
            addView(enginePicker())
            addBelow(signalPanel(wide), 12)
            startPause = press("Canlı Çeviriyi Başlat", Miami.aqua, ::toggle)
            stop = press("Durdur", Miami.coral) { send(LiveAudioService.STOP) }
            addBelow(actionRow(startPause, stop), 10)
        }
        val subtitles = subtitlePanel()
        if (wide) {
            content.addView(row().apply {
                gravity = Gravity.TOP
                addView(controls, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(7) })
                addView(subtitles, LinearLayout.LayoutParams(0, -2, 1.25f).apply { marginStart = dp(7) })
            })
        } else {
            content.addView(controls)
            content.addBelow(subtitles, 12)
        }
        setContentView(FrameLayout(this).apply {
            addView(ImageView(context).apply {
                setImageResource(R.drawable.miami_waterfront)
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                foreground = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xE9090B19.toInt(), 0x7C151027, 0xED090B19.toInt()))
            }, FrameLayout.LayoutParams(-1, -1))
            addView(screen, FrameLayout.LayoutParams(-1, -1))
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                screen.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(this)
        })
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        renderChoice()
        render(LiveAudioSession.state)
        if (savedInstanceState == null && ValueAnimator.areAnimatorsEnabled()) {
            content.alpha = 0f
            content.translationY = dp(10).toFloat()
            content.animate().alpha(1f).translationY(0f).setDuration(220).start()
        }
    }

    override fun onStart() {
        super.onStart()
        LiveAudioSession.observe(observer)
    }

    override fun onStop() {
        LiveAudioSession.remove(observer)
        super.onStop()
    }

    private fun enginePicker() = miamiPanel(Miami.pink).apply {
        addView(copy("Yapay zekâ çeviri motoru", 14, Miami.pink, true).apply { isAccessibilityHeading = true })
        toz = press(AudioEngine.TOZ.title) { select(AudioEngine.TOZ) }
        gta = press(AudioEngine.GTA.title) { select(AudioEngine.GTA) }
        addBelow(actionRow(toz, gta), 8)
    }

    private fun signalPanel(wide: Boolean) = miamiPanel(Miami.aqua).apply {
        addView(copy("Telefon mikrofonu", 14, Miami.aqua, true).apply { isAccessibilityHeading = true })
        wave = VoiceWave(context)
        addBelow(wave.apply {
            background = filled(0xFF151429.toInt(), 17)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, 8)
        wave.layoutParams.height = dp(if (wide) 56 else 80)
        status = copy("", 14, Palette.white, true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addBelow(status, 8)
    }

    private fun subtitlePanel() = miamiPanel(Miami.lavender).apply {
        addView(copy("Türkçe altyazı", 14, Miami.lavender, true).apply { isAccessibilityHeading = true })
        mission = copy("", 14, Miami.aqua, true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addBelow(mission, 8)
        translated = copy("", 24, Palette.white, true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            minHeight = dp(72)
        }
        addBelow(translated, 8)
        original = copy("", 14, Palette.quiet)
        addBelow(original, 4)
        translationInfo = copy("", 12, Miami.pink, true)
        addBelow(translationInfo, 10)
    }

    private fun select(engine: AudioEngine) {
        if (LiveAudioSession.state.active || engine == selection) return
        selection = engine
        AudioEngine.select(this, engine)
        LiveAudioSession.update { AudioState(stage = it.stage, issue = it.issue) }
        renderChoice()
        render(LiveAudioSession.state)
    }

    private fun renderChoice() {
        toz.miamiChoice(selection == AudioEngine.TOZ, Miami.aqua)
        gta.miamiChoice(selection == AudioEngine.GTA, Miami.pink)
    }

    private fun render(state: AudioState) {
        toz.isEnabled = !state.active
        gta.isEnabled = !state.active
        toz.alpha = if (state.active && selection != AudioEngine.TOZ) .52f else 1f
        gta.alpha = if (state.active && selection != AudioEngine.GTA) .52f else 1f
        startPause.isEnabled = state.stage != AudioStage.PREPARING
        startPause.setLabel(when (state.stage) {
            AudioStage.LISTENING, AudioStage.INTERRUPTED -> "Duraklat"
            AudioStage.PAUSED -> "Devam et"
            AudioStage.PREPARING -> "Hazırlanıyor"
            else -> "Canlı Çeviriyi Başlat"
        })
        stop.visibility = if (state.stage == AudioStage.PAUSED || state.active) View.VISIBLE else View.GONE
        status.setLabel(state.issue ?: when (state.stage) {
            AudioStage.PREPARING -> "Ses motoru hazırlanıyor"
            AudioStage.INTERRUPTED -> "Mikrofon bekleniyor"
            AudioStage.PAUSED -> "Duraklatıldı"
            AudioStage.LISTENING -> when {
                state.meter.clipped -> "Ses çok yüksek"
                state.meter.talking -> "Konuşma algılandı"
                else -> "Dinleniyor"
            }
            else -> "Portal sesini çevirmek için başlat."
        })
        wave.level(if (state.stage == AudioStage.LISTENING) state.meter else null)

        mission.visibility = if (selection == AudioEngine.GTA) View.VISIBLE else View.GONE
        mission.setLabel(state.mission?.missionName ?: if (state.missionArchiveUnavailable) "Görev arşivi açılamadı"
            else if (state.active) "Görev aranıyor" else "Otomatik görev algılama")
        val subtitle = state.subtitle
        val source = subtitle?.english ?: state.failed ?: state.pending.orEmpty()
        original.visibility = if (source.isBlank()) View.GONE else View.VISIBLE
        original.setLabel(source)
        val text = subtitle?.turkish ?: when {
            state.failed != null -> "Çeviri alınamadı"
            state.pending != null -> "Çevriliyor"
            else -> "Altyazı bekleniyor"
        }
        if (translated.text.toString() != text) translated.text = speakers.style(text)
        val info = when {
            state.pending != null -> "Yeni konuşma çevriliyor"
            state.failed != null -> "Son konuşma çevrilemedi"
            subtitle != null -> "${if (subtitle.fromArchive) "GTA 6 arşivi" else "Töz-Çevir-1"} · ${subtitle.latencyMs} ms"
            else -> ""
        }
        translationInfo.visibility = if (info.isBlank()) View.GONE else View.VISIBLE
        translationInfo.setLabel(info)
    }

    private fun TextView.setLabel(value: String) { if (text != value) text = value }

    private fun toggle() {
        if (LiveAudioSession.state.active) send(LiveAudioService.PAUSE)
        else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            send(LiveAudioService.START)
        } else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE)
    }

    private fun send(action: String) {
        val intent = Intent(this, LiveAudioService::class.java).setAction(action)
        try {
            if (action == LiveAudioService.START) startForegroundService(intent) else startService(intent)
        } catch (_: RuntimeException) {
            LiveAudioSession.update { AudioState(AudioStage.ERROR, issue = "Mikrofon açılamadı. Tekrar başlatmayı dene.") }
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != MICROPHONE) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) send(LiveAudioService.START)
        else LiveAudioSession.update { AudioState(AudioStage.ERROR, issue = "Canlı çeviri için mikrofon izni gerekli.") }
    }

    private companion object {
        const val TITLE = "Canlı Ses Çevirisi"
        const val MICROPHONE = 170
    }
}

internal object LiveAudioEntry {
    @JvmStatic
    fun add(activity: Activity, content: LinearLayout) {
        content.addBelow(activity.navTile(
            "Canlı Ses Çevirisi", "Portal sesini Türkçe altyazıya dönüştür",
            android.R.drawable.ic_btn_speak_now, Miami.pink, 0xFF452450.toInt() to 0xFF172E3D.toInt(),
        ) { activity.startActivity(Intent(activity, LiveAudioActivity::class.java)) }, 12)
    }
}

private class VoiceWave(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val history = FloatArray(32)
    private var last: SpeechMeter? = null

    fun level(meter: SpeechMeter?) {
        if (meter == null && last == null) return
        last = meter
        history.copyInto(history, destinationOffset = 0, startIndex = 1)
        history[history.lastIndex] = meter?.let {
            val volume = ((it.db + 68f) / 50f).coerceIn(0f, 1f)
            if (it.talking) volume else volume * .26f
        } ?: 0f
        if (meter == null) history.fill(0f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        paint.shader = if (w > 0) LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(Miami.aqua, Miami.lavender, Miami.pink, Miami.coral), null, Shader.TileMode.CLAMP) else null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val margin = context.dp(13).toFloat()
        val step = ((width - margin * 2) / history.size).coerceAtLeast(2f)
        val radius = step * .25f
        val center = height / 2f
        for (i in history.indices) {
            val x = margin + step * (i + .5f)
            val length = context.dp(2) + history[i] * height * .41f
            paint.alpha = if (last == null) 125 else 238
            canvas.drawRoundRect(x - radius, center - length, x + radius, center + length, radius, radius, paint)
        }
    }
}
