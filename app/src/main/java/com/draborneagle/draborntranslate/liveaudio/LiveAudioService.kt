// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.draborneagle.draborntranslate.GameTranslatorEngine
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiveAudioService : Service() {
    private val workers = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private var run: PortalVoiceRun? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Canlı Ses Çevirisi", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> end(AudioState())
            PAUSE -> end(AudioState(stage = AudioStage.PAUSED, subtitle = LiveAudioSession.state.subtitle))
            START -> if (run == null) start()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Mikrofon izni kapalı.")
            }
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            foreground = true
        } catch (error: RuntimeException) {
            Log.w("LiveAudio", "Mikrofon hizmeti başlatılamadı", error)
            end(AudioState(AudioStage.ERROR, issue = "Ekran açıkken mikrofon iznini verip tekrar başlat."))
            return
        }
        val portal = PortalVoiceRun(applicationContext, AudioEngine.selected(this), main) { message ->
            end(AudioState(AudioStage.ERROR, issue = message))
        }
        run = portal
        LiveAudioSession.update { AudioState(AudioStage.PREPARING) }
        workers.execute(portal::listen)
        if (portal.engine == AudioEngine.GTA) workers.execute(portal::loadMissions)
    }

    private fun end(state: AudioState) {
        run?.close()
        run = null
        LiveAudioSession.update { state }
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    override fun onDestroy() {
        run?.close()
        if (run != null) LiveAudioSession.update { AudioState() }
        run = null
        main.removeCallbacksAndMessages(null)
        workers.shutdownNow()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val back = PendingIntent.getActivity(this, 1, Intent(this, LiveAudioActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, LiveAudioService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Canlı Ses Çevirisi")
            .setContentText("Telefon mikrofonu açık")
            .setContentIntent(back)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, "Durdur", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "live-voice"
        private const val NOTIFICATION = 718
        internal const val START = "live_audio.START"
        internal const val STOP = "live_audio.STOP"
        internal const val PAUSE = "live_audio.PAUSE"
    }
}

private class PortalVoiceRun(
    private val context: Context,
    val engine: AudioEngine,
    private val main: Handler,
    private val fail: (String) -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val lastDecodedEnd = AtomicLong(Long.MIN_VALUE)
    @Volatile private var captureEpoch = Long.MIN_VALUE
    private val verifier = LiveSpeechVerifier(context)
    private val translator = GameTranslatorEngine(context, engine.profile)
    private val translation = AudioTranslationSession(SystemClock::elapsedRealtime, { input, current, done ->
        translator.translateCaption(input, current, done, inferredPunctuation = true)
    }) { update ->
        LiveAudioSession.update { state ->
            state.copy(mission = update.mission, subtitle = update.subtitle ?: state.subtitle,
                pending = update.pending, failed = update.failed)
        }
    }
    private val microphone = LiveMicrophone(context) { source, message ->
        if (source == null) captureEpoch = Long.MIN_VALUE
        post {
            if (source == null) {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    fail("Mikrofon izni kapatıldı.")
                } else {
                    translation.reset()
                    LiveAudioSession.update { it.copy(stage = AudioStage.INTERRUPTED,
                        meter = SpeechMeter(-90f, false, false), pending = null, issue = message) }
                }
            } else {
                LiveAudioSession.update { it.copy(stage = AudioStage.LISTENING, issue = null) }
            }
        }
    }

    private fun verify(phrase: SpeechReview) {
        fun current() = !closed.get() && captureEpoch == phrase.epoch && lastDecodedEnd.get() < phrase.line.endMs
        verifier.verify(phrase, ::current) { confirmed ->
            post { if (current()) translation.heard(confirmed) }
        }
    }

    fun loadMissions() {
        if (closed.get()) return
        val index = runCatching { MissionSpeechIndex.load(context) }
            .onFailure { Log.w("LiveAudio", "Görev arşivi hazırlanamadı", it) }.getOrNull()
        post {
            if (index == null || index.isEmpty) LiveAudioSession.update { it.copy(missionArchiveUnavailable = true) }
            else translation.missions = MissionSpeech(index)
        }
    }

    fun listen() {
        val power = context.getSystemService(PowerManager::class.java)
        val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DraBornTranslate:LiveVoice")
        wake.setReferenceCounted(false)
        try {
            if (closed.get()) return
            translator.prepare {}
            val recognizer = PortalSpeechRecognizer(context, engine == AudioEngine.GTA, ::verify) { phrase ->
                lastDecodedEnd.set(phrase.endMs)
                post { translation.heard(phrase) }
            }
            recognizer.use {
                if (closed.get()) return
                microphone.start()
                val time = SystemClock.elapsedRealtime()
                var renewAt = time + WAKE_MS - 30_000L
                wake.acquire(WAKE_MS)
                var lastMeter = 0L
                while (!closed.get()) {
                    val now = SystemClock.elapsedRealtime()
                    if (now >= renewAt) {
                        wake.acquire(WAKE_MS)
                        renewAt = now + WAKE_MS - 30_000L
                    }
                    val frame = microphone.next() ?: continue
                    captureEpoch = frame.epoch
                    val meter = it.push(frame)
                    if (now - lastMeter >= 64L) {
                        lastMeter = now
                        post {
                            LiveAudioSession.update { state ->
                                if (state.stage != AudioStage.LISTENING) state
                                else state.copy(meter = meter, mission = translation.missions?.active(now))
                            }
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Log.w("LiveAudio", "Ses tanıma motoru durdu", error)
            post { fail("Ses tanıma açılamadı. Yeniden başlatmayı dene.") }
        } catch (error: LinkageError) {
            Log.w("LiveAudio", "Ses tanıma çalışma zamanı yüklenemedi", error)
            post { fail("Bu cihazda ses tanıma motoru yüklenemedi.") }
        } finally {
            microphone.close()
            runCatching { microphone.await() }
            if (wake.isHeld) wake.release()
        }
    }

    private fun post(action: () -> Unit) { main.post { if (!closed.get()) action() } }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        microphone.close()
        verifier.close()
        translation.reset()
        translator.close()
    }

    private companion object { const val WAKE_MS = 1_800_000L }
}
