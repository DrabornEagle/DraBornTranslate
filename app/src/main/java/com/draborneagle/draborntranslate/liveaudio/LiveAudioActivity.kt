// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.RippleDrawable
import android.graphics.text.LineBreaker
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.R
import com.draborneagle.draborntranslate.actionRow
import com.draborneagle.draborntranslate.addBelow
import com.draborneagle.draborntranslate.backButton
import com.draborneagle.draborntranslate.camera.CameraCaptionColors
import com.draborneagle.draborntranslate.copy
import com.draborneagle.draborntranslate.dp
import com.draborneagle.draborntranslate.filled
import com.draborneagle.draborntranslate.navTile
import com.draborneagle.draborntranslate.row
import com.draborneagle.draborntranslate.scrollColumn
import com.draborneagle.draborntranslate.stack

class LiveAudioActivity : Activity() {
    private val speakers = CameraCaptionColors()
    private lateinit var selection: AudioEngine
    private lateinit var normalMode: Button
    private lateinit var gtaMode: Button
    private lateinit var startPause: Button
    private lateinit var stop: Button
    private lateinit var status: TextView
    private lateinit var microphoneIssue: TextView
    private lateinit var mission: TextView
    private lateinit var translationInfo: TextView
    private lateinit var translated: TextView
    private lateinit var sourceBlock: LinearLayout
    private lateinit var original: TextView
    private lateinit var wave: VoiceWave
    private var wide = false
    private val observer: (AudioState) -> Unit = ::render

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selection = AudioEngine.selected(this)
        wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (scroll, content) = scrollColumn()
        val screen = stack().apply {
            addView(header())
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val controls = stack().apply {
            addView(enginePicker())
            addBelow(microphonePanel(), if (wide) 8 else 10)
        }
        val captions = subtitlePanel()
        if (wide) {
            content.setPadding(dp(16), dp(7), dp(16), dp(8))
            content.addView(row().apply {
                gravity = Gravity.TOP
                addView(controls, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
                addView(captions, LinearLayout.LayoutParams(0, -1, 1.16f).apply { marginStart = dp(6) })
            })
        } else {
            val artworkHeight = ((resources.configuration.screenHeightDp - 490) * .36f).toInt().coerceIn(14, 144)
            content.setPadding(dp(16), dp(artworkHeight), dp(16), dp(14))
            content.addView(controls)
            content.addView(captions, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = dp(11) })
        }
        setContentView(FrameLayout(this).apply {
            addView(voiceArtwork(), FrameLayout.LayoutParams(-1, -1))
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
            content.translationY = dp(8).toFloat()
            content.animate().alpha(1f).translationY(0f).setDuration(230).start()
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

    private fun header() = row().apply {
        setPadding(dp(16), dp(5), dp(16), dp(5))
        val back = backButton(VoiceColors.pink) { finish() }.apply {
            setColorFilter(VoiceColors.pink)
            background = RippleDrawable(ColorStateList.valueOf(0x32FFFFFF),
                voiceGradient(16, 0xBBE18AC1.toInt(), 0xE82F1A36.toInt(), 0xF0152035.toInt()), null)
        }
        addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(copy(TITLE, 22, Palette.white, true).apply {
            isAccessibilityHeading = true
            setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0xE009101E.toInt())
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    }

    private fun enginePicker() = voiceCard(compact = wide).apply {
        addView(copy("Çeviri motoru", 14, VoiceColors.soft, true).apply { isAccessibilityHeading = true })
        normalMode = voiceMode(AudioEngine.TOZ, wide) { select(AudioEngine.TOZ) }
        gtaMode = voiceMode(AudioEngine.GTA, wide) { select(AudioEngine.GTA) }
        addBelow(row().apply {
            addView(normalMode, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(5) })
            addView(gtaMode, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(5) })
        }, 8)
    }

    private fun microphonePanel() = voiceCard(compact = wide).apply {
        status = copy("", 12, VoiceColors.soft, true).apply {
            maxWidth = dp(112)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addView(row().apply {
            addView(voiceGlyph(R.drawable.ic_live_audio_mic, VoiceColors.aqua),
                LinearLayout.LayoutParams(dp(32), dp(32)))
            addView(copy("Telefon mikrofonu", 15, Palette.white, true).apply { isAccessibilityHeading = true },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8); marginEnd = dp(6) })
            addView(status, LinearLayout.LayoutParams(-2, -2))
        })
        wave = VoiceWave(context).apply {
            background = voiceGradient(13, VoiceColors.line, 0xFF0A1326.toInt(), 0xFF1C1530.toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(wave, LinearLayout.LayoutParams(-1, dp(if (wide) 34 else 54)).apply { topMargin = dp(if (wide) 6 else 9) })
        microphoneIssue = copy("", 14, VoiceColors.coral).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addBelow(microphoneIssue, 7)
        startPause = voiceAction("Canlı Çeviriyi Başlat", primary = true, compact = wide, action = ::toggle)
        stop = voiceAction("Durdur", primary = false, compact = wide) { send(LiveAudioService.STOP) }
        addBelow(actionRow(startPause, stop), if (wide) 7 else 10)
    }

    private fun subtitlePanel() = voiceCard(captions = true, compact = wide).apply {
        minimumHeight = dp(if (wide) 208 else 166)
        addView(View(context).apply {
            background = voiceGradient(2, 0, VoiceColors.pink, VoiceColors.lavender, VoiceColors.aqua)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, dp(2)).apply { bottomMargin = dp(12) })
        addView(row().apply {
            addView(voiceGlyph(R.drawable.ic_mission_text, VoiceColors.lavender),
                LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(copy("Türkçe altyazı", 16, Palette.white, true).apply { isAccessibilityHeading = true },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(9) })
        })
        mission = copy("", 13, VoiceColors.aqua, true).apply {
            background = filled(0xFF153241.toInt(), 12, 0x567AF3DE)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addView(mission, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        translated = copy("", 24, Palette.white, true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
            setLineSpacing(dp(4).toFloat(), 1f)
            letterSpacing = -.013f
        }
        addBelow(translated, 10)
        original = copy("", 15, VoiceColors.soft).apply {
            breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        sourceBlock = stack().apply {
            addView(View(context).apply { setBackgroundColor(VoiceColors.line) }, LinearLayout.LayoutParams(-1, dp(1)))
            addBelow(copy("İngilizce", 12, VoiceColors.lavender, true), 8)
            addBelow(original, 2)
        }
        addBelow(sourceBlock, 11)
        translationInfo = copy("", 12, VoiceColors.pink, true)
        addBelow(translationInfo, 8)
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
        normalMode.isSelected = selection == AudioEngine.TOZ
        gtaMode.isSelected = selection == AudioEngine.GTA
    }

    private fun render(state: AudioState) {
        normalMode.isEnabled = !state.active
        gtaMode.isEnabled = !state.active
        renderMicrophone(state)
        renderSubtitles(state)
    }

    private fun renderMicrophone(state: AudioState) {
        val stage = state.stage
        val canPause = stage == AudioStage.LISTENING || stage == AudioStage.INTERRUPTED
        val label = when {
            canPause -> "Duraklat"
            stage == AudioStage.PAUSED -> "Devam et"
            stage == AudioStage.PREPARING -> "Hazırlanıyor"
            else -> "Canlı Çeviriyi Başlat"
        }
        if (startPause.text != label || startPause.compoundDrawablesRelative[0] == null) {
            startPause.text = label
            val icon = if (canPause) android.R.drawable.ic_media_pause else R.drawable.ic_portal_play
            startPause.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        }
        startPause.isEnabled = stage != AudioStage.PREPARING
        val showStop = stage == AudioStage.PAUSED || state.active
        val stopVisibility = if (showStop) View.VISIBLE else View.GONE
        if (stop.visibility != stopVisibility) {
            stop.visibility = stopVisibility
            startPause.layoutParams = (startPause.layoutParams as LinearLayout.LayoutParams).apply {
                marginEnd = if (showStop) dp(5) else 0
            }
        }

        val (caption, accent) = when (stage) {
            AudioStage.PREPARING -> "Hazırlanıyor" to VoiceColors.lavender
            AudioStage.INTERRUPTED -> "Bekleniyor" to VoiceColors.coral
            AudioStage.PAUSED -> "Duraklatıldı" to VoiceColors.lavender
            AudioStage.ERROR -> "Mikrofon kapalı" to VoiceColors.coral
            AudioStage.LISTENING -> when {
                state.meter.clipped -> "Ses yüksek" to VoiceColors.coral
                state.meter.talking -> "Konuşma var" to VoiceColors.aqua
                else -> "Dinleniyor" to VoiceColors.aqua
            }
            AudioStage.READY -> "Hazır" to VoiceColors.soft
        }
        if (status.text != caption || status.currentTextColor != accent) {
            status.text = caption
            status.setTextColor(accent)
            status.background = filled(0xFF15263A.toInt(), 10, (accent and 0x00FFFFFF) or 0x49000000)
        }
        microphoneIssue.visibility = if (state.issue == null) View.GONE else View.VISIBLE
        microphoneIssue.setLabel(state.issue.orEmpty())
        wave.level(state.meter.takeIf { stage == AudioStage.LISTENING })
    }

    private fun renderSubtitles(state: AudioState) {
        mission.visibility = if (selection == AudioEngine.GTA) View.VISIBLE else View.GONE
        mission.setLabel(state.mission?.missionName ?: when {
            state.missionArchiveUnavailable -> "Görev arşivi açılamadı"
            state.active -> "Görev aranıyor"
            else -> "Otomatik görev algılama"
        })
        val subtitle = state.subtitle
        val source = subtitle?.english ?: state.failed ?: state.pending.orEmpty()
        sourceBlock.visibility = if (source.isBlank()) View.GONE else View.VISIBLE
        original.setLabel(source)
        val text = subtitle?.turkish ?: when {
            state.failed != null -> "Çeviri alınamadı"
            state.pending != null -> "Çevriliyor"
            else -> "Altyazı bekleniyor"
        }
        if (translated.text.toString() != text) translated.text = speakers.style(text)
        val size = if (subtitle == null) 20f else if (wide) 23f else 24f
        val pixels = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)
        if (translated.textSize != pixels) translated.textSize = size
        translated.setTextColor(if (subtitle == null) VoiceColors.soft else Palette.white)
        val info = when {
            subtitle == null -> ""
            state.pending != null -> "Yeni konuşma çevriliyor"
            state.failed != null -> "Son konuşma çevrilemedi"
            else -> "${if (subtitle.fromArchive) AudioEngine.GTA.title else AudioEngine.TOZ.title} · ${subtitle.latencyMs} ms"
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
            R.drawable.ic_live_audio_mic, VoiceColors.pink, 0xFF452450.toInt() to 0xFF172E3D.toInt(),
        ) { activity.startActivity(Intent(activity, LiveAudioActivity::class.java)) }, 12)
    }
}
