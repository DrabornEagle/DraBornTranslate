// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet

internal enum class LiveMode(val label: String, val color: Int, val silenceMs: Int, val maxPhraseMs: Int) {
    FAST("Ultra Hızlı", 0xFF68E8DF.toInt(), 192, 2900),
    BALANCED("Akıllı Dengeli", 0xFFFF84BB.toInt(), 256, 3600),
    QUALITY("Maksimum Kalite", 0xFFC8A6FF.toInt(), 320, 4400),
}

internal enum class NoiseProfile(val label: String) {
    FAST("Hızlı"), BALANCED("Dengeli"), CLEAR("Maksimum Netlik"),
}

internal enum class CaptionFont(val label: String, val family: String) {
    SANS("Sade", "sans-serif"), ROUND("Yuvarlak", "sans-serif-medium"),
    SERIF("Serif", "serif"), MONO("Sabit genişlik", "monospace"),
}

internal enum class CaptionAlignment(val label: String) {
    LEFT("Sol"), CENTER("Orta"), RIGHT("Sağ"),
}

internal data class CaptionStyle(
    val size: Int = 29,
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val font: CaptionFont = CaptionFont.SANS,
    val bold: Boolean = true,
    val outline: Boolean = true,
    val shadow: Boolean = true,
    val lineSpacing: Int = 3,
    val alignment: CaptionAlignment = CaptionAlignment.CENTER,
    val x: Float = .50f,
    val y: Float = .80f,
    val panelColor: Int = 0xFF000000.toInt(),
    val transparency: Int = 25,
    val panelEnabled: Boolean = true,
    val screenColor: Int = 0xFF000000.toInt(),
    val durationMs: Int = 3200,
    val autoDuration: Boolean = true,
    val showEnglish: Boolean = false,
    val showSpeaker: Boolean = true,
    val speakerColors: Boolean = true,
    val maxLines: Int = 3,
) {
    fun timeFor(text: String, spokenMs: Long): Long {
        val duration = if (autoDuration) (620L + text.codePointCount(0, text.length) * 53).coerceIn(1450, 8000)
            else durationMs.toLong()
        return maxOf(duration, spokenMs.coerceAtMost(8000))
    }
}

internal data class MicCalibration(
    val source: Int,
    val gain: Float,
    val floorDb: Float,
    val quality: String,
    val profile: NoiseProfile,
)

internal data class LiveOptions(
    val mode: LiveMode,
    val noise: NoiseProfile,
    val model: String,
    val automaticMission: Boolean,
    val manualMission: String?,
    val saveHistory: Boolean,
    val microphone: MicCalibration?,
    val contextualTranslation: Boolean = true,
)

internal class LiveSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("live_audio", Context.MODE_PRIVATE)

    fun options(): LiveOptions {
        val mode = enum(prefs.getString("mode", null), LiveMode.BALANCED)
        val mic = if (prefs.contains("micSource")) MicCalibration(
            prefs.getInt("micSource", MediaRecorder.AudioSource.VOICE_RECOGNITION),
            prefs.getFloat("micGain", 1f), prefs.getFloat("noiseFloor", -58f),
            prefs.getString("micQuality", "Kalibrasyon tamamlandı").orEmpty(),
            enum(prefs.getString("micFilter", null), NoiseProfile.BALANCED),
        ) else null
        val selected = prefs.getString("model", "auto").orEmpty()
        val model = if (selected.startsWith("zipformer") && !prefs.getBoolean("modelV21", false)) "auto" else selected
        return LiveOptions(
            mode,
            enum(prefs.getString("noise", null), when (mode) {
                LiveMode.FAST -> NoiseProfile.FAST
                LiveMode.BALANCED -> mic?.profile ?: NoiseProfile.BALANCED
                LiveMode.QUALITY -> NoiseProfile.CLEAR
            }),
            model,
            prefs.getBoolean("autoMission", true),
            prefs.getString("manualMission", null),
            prefs.getBoolean("history", true),
            mic,
            prefs.getBoolean("contextualTranslation", true),
        )
    }

    fun setMode(value: LiveMode) { prefs.edit().putString("mode", value.name).remove("noise").apply() }
    fun setNoise(value: NoiseProfile) { prefs.edit().putString("noise", value.name).apply() }
    fun setModel(value: String) { prefs.edit().putString("model", value).putBoolean("modelV21", true).apply() }
    fun setContextualTranslation(value: Boolean) { prefs.edit().putBoolean("contextualTranslation", value).apply() }
    fun setAutoMission(value: Boolean) { prefs.edit().putBoolean("autoMission", value).apply() }
    fun setManualMission(value: String?) { prefs.edit().putString("manualMission", value).apply() }
    fun setHistory(value: Boolean) { prefs.edit().putBoolean("history", value).apply() }

    fun saveCalibration(value: MicCalibration) {
        prefs.edit().putInt("micSource", value.source).putFloat("micGain", value.gain)
            .putFloat("noiseFloor", value.floorDb).putString("micQuality", value.quality)
            .putString("micFilter", value.profile.name).apply()
    }

    fun caption() = CaptionStyle().let { d ->
        CaptionStyle(
            prefs.getInt("size", d.size), prefs.getInt("textColor", d.textColor),
            enum(prefs.getString("font", null), d.font), prefs.getBoolean("bold", d.bold),
            prefs.getBoolean("outline", d.outline), prefs.getBoolean("shadow", d.shadow),
            prefs.getInt("lineSpacing", d.lineSpacing), enum(prefs.getString("alignment", null), d.alignment),
            prefs.getFloat("x", d.x), prefs.getFloat("y", d.y), prefs.getInt("panelColor", d.panelColor),
            prefs.getInt("transparency", d.transparency), prefs.getBoolean("panelEnabled", d.panelEnabled),
            prefs.getInt("screenColor", d.screenColor), prefs.getInt("duration", d.durationMs),
            prefs.getBoolean("autoDuration", d.autoDuration), prefs.getBoolean("english", d.showEnglish),
            prefs.getBoolean("speaker", d.showSpeaker), prefs.getBoolean("speakerColors", d.speakerColors),
            prefs.getInt("maxLines", d.maxLines),
        )
    }

    fun saveCaption(value: CaptionStyle) {
        with(value) {
            prefs.edit().putInt("size", size).putInt("textColor", textColor).putString("font", font.name)
                .putBoolean("bold", bold).putBoolean("outline", outline).putBoolean("shadow", shadow)
                .putInt("lineSpacing", lineSpacing).putString("alignment", alignment.name)
                .putFloat("x", x).putFloat("y", y).putInt("panelColor", panelColor)
                .putInt("transparency", transparency).putBoolean("panelEnabled", panelEnabled)
                .putInt("screenColor", screenColor).putInt("duration", durationMs)
                .putBoolean("autoDuration", autoDuration).putBoolean("english", showEnglish)
                .putBoolean("speaker", showSpeaker).putBoolean("speakerColors", speakerColors)
                .putInt("maxLines", maxLines).apply()
        }
    }

    private inline fun <reified T : Enum<T>> enum(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback
}

internal enum class LiveStatus(val label: String) {
    IDLE("Hazır"), STARTING("Modeller hazırlanıyor"), LISTENING("Dinleniyor"),
    PAUSED("Duraklatıldı"), INTERRUPTED("Mikrofon bekleniyor"), CALIBRATING("Kalibrasyon"), ERROR("Dikkat"),
}

internal data class LiveCaption(
    val english: String,
    val turkish: String,
    val speaker: String? = null,
    val portrait: String? = null,
    val mission: String? = null,
    val missionEnglish: String? = null,
    val scene: String? = null,
    val archived: Boolean = false,
    val wallTime: Long,
    val startMs: Long,
    val endMs: Long,
    val sessionStarted: Long,
)

internal data class LiveState(
    val status: LiveStatus = LiveStatus.IDLE,
    val note: String = "",
    val rmsDb: Float = -90f,
    val clipped: Boolean = false,
    val voice: Boolean = false,
    val lostFrames: Long = 0,
    val recognized: Long = 0,
    val filtered: Long = 0,
    val skipped: Long = 0,
    val activeModel: String = "",
    val activeTranslation: String = "",
    val source: String = "",
    val quality: String = "",
    val onsetMs: Long? = null,
    val firstPartialMs: Long? = null,
    val caption: LiveCaption? = null,
    val visibleUntil: Long = 0,
    val fromStartMs: Long? = null,
    val fromEndMs: Long? = null,
    val archiveMs: Long? = null,
    val inferenceMs: Long? = null,
    val stableEnglish: String = "",
    val mission: String? = null,
    val missionEnglish: String? = null,
    val scene: String? = null,
    val thermal: String = "",
)

internal object LiveSession {
    private val main = Handler(Looper.getMainLooper())
    private val observers = CopyOnWriteArraySet<(LiveState) -> Unit>()
    private var pending = false
    private var version = 0L
    @Volatile var value = LiveState()
        private set

    @Synchronized fun newRun(status: LiveStatus, options: LiveOptions? = null): Long {
        version++
        val paused = status == LiveStatus.PAUSED
        value = LiveState(status, quality = options?.microphone?.quality.orEmpty(),
            caption = if (paused) value.caption else null,
            visibleUntil = if (paused) value.visibleUntil else 0L)
        dispatch()
        return version
    }

    @Synchronized fun update(run: Long, change: (LiveState) -> LiveState) {
        if (run != version) return
        value = change(value)
        dispatch()
    }

    fun observe(observer: (LiveState) -> Unit) {
        observers.add(observer)
        observer(value)
    }

    fun remove(observer: (LiveState) -> Unit) { observers.remove(observer) }

    @Synchronized private fun dispatch() {
        if (pending) return
        pending = true
        main.post {
            val state = synchronized(this) { pending = false; value }
            observers.forEach { it(state) }
        }
    }

    fun visible(state: LiveState, now: Long = SystemClock.elapsedRealtime()): LiveCaption? =
        state.caption?.takeIf { now < state.visibleUntil }
}
