// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.Manifest
import android.app.ActivityManager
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
import android.os.Process
import android.os.SystemClock
import com.draborneagle.draborntranslate.GameTranslatorEngine
import com.draborneagle.draborntranslate.WhisperClipNative
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LiveAudioService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: LiveSettings
    private var job: AutoCloseable? = null
    private var generation = 0L
    private var sessionTime = 0L
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = LiveSettings(this)
        manager().createNotificationChannel(NotificationChannel(CHANNEL, "Canlı Ses Çevirisi",
            NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (val action = intent?.action) {
            STOP -> end()
            PAUSE -> if (foreground && job != null) {
                job?.close()
                job = null
                generation = LiveSession.newRun(LiveStatus.PAUSED, settings.options())
                manager().notify(NOTIFICATION_ID, notification(LiveStatus.PAUSED))
            }
            START, RESUME, CALIBRATE, RESTART -> start(action)
        }
        return START_NOT_STICKY
    }

    private fun start(action: String) {
        val requested = if (action == CALIBRATE) LiveStatus.CALIBRATING else LiveStatus.STARTING
        if (action == START && job != null) return
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Mikrofon izni gerekli.")
            }
            startForeground(NOTIFICATION_ID, notification(requested), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            foreground = true
        } catch (_: SecurityException) {
            end(LiveStatus.ERROR, "Canlı sesi başlatmak için uygulama açıkken mikrofon izni ver.")
            return
        } catch (_: IllegalStateException) {
            end(LiveStatus.ERROR, "Android mikrofonu açamadı. Ekran açıkken yeniden dene.")
            return
        }
        if (action == START || sessionTime == 0L) sessionTime = System.currentTimeMillis()
        val options = settings.options()
        job?.close()
        generation = LiveSession.newRun(requested, options)
        val id = generation
        job = if (action == CALIBRATE) {
            val calibration = LiveCalibration(this, id)
            worker.execute {
                val result = runCatching { calibration.run() }
                main.post {
                    if (generation != id) return@post
                    val mic = result.getOrNull()
                    if (mic != null) {
                        settings.saveCalibration(mic)
                        end(LiveStatus.IDLE, "Mikrofon kalibrasyonu tamamlandı. " + mic.quality)
                    } else {
                        end(LiveStatus.ERROR, result.exceptionOrNull()?.localizedMessage
                            ?: "Konuşma algılanamadı. Portal sesini açıp tekrar dene.")
                    }
                }
            }
            calibration
        } else {
            val run = LiveRun(this, id, sessionTime, settings, options) { failure ->
                main.post { if (generation == id) end(LiveStatus.ERROR, failure) }
            }
            worker.execute(run::record)
            run
        }
    }

    private fun end(status: LiveStatus = LiveStatus.IDLE, note: String = "") {
        job?.close()
        job = null
        sessionTime = 0L
        generation = LiveSession.newRun(status, settings.options())
        if (note.isNotEmpty()) LiveSession.update(generation) { it.copy(note = note) }
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    override fun onDestroy() {
        if (foreground || job != null) {
            job?.close()
            job = null
            generation = LiveSession.newRun(LiveStatus.IDLE, settings.options())
        }
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun manager() = getSystemService(NotificationManager::class.java)

    private fun notification(status: LiveStatus): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, LiveAudioActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, LiveAudioService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val content = when (status) {
            LiveStatus.PAUSED -> "Duraklatıldı"
            LiveStatus.CALIBRATING -> "Mikrofon kalibre ediliyor"
            else -> "Mikrofon etkin · Türkçe altyazı cihazda"
        }
        return Notification.Builder(this, CHANNEL).setContentTitle("Canlı Ses Çevirisi")
            .setContentText(content).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, "Durdur", stop).build()).build()
    }

    companion object {
        private const val CHANNEL = "live-audio"
        private const val NOTIFICATION_ID = 718
        internal const val START = "live_audio.START"
        internal const val RESUME = "live_audio.RESUME"
        internal const val RESTART = "live_audio.RESTART"
        internal const val CALIBRATE = "live_audio.CALIBRATE"
        internal const val PAUSE = "live_audio.PAUSE"
        internal const val STOP = "live_audio.STOP"
    }
}

private class LiveRun(
    private val context: Context,
    private val id: Long,
    private val sessionTime: Long,
    private val settings: LiveSettings,
    private val initial: LiveOptions,
    private val failure: (String) -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean()
    private val pending = ArrayBlockingQueue<SpeechPhrase>(4)
    private val reviewer = Executors.newSingleThreadExecutor { task -> Thread(task, "DraBorn-live-review") }
    private val reviewing = AtomicBoolean()
    private val power = context.getSystemService(PowerManager::class.java)
    private val archive = LiveArchive(context)
    private val whisper = WhisperVerifier(context)
    private val music = LiveMusicGate(context)
    private val punctuation = DialoguePunctuation(context)
    private val contextual = LiveContextModel(context, initial)
    private val player = CaptionQueue(context, id, settings)
    private val microphone = LiveMicrophone(context) { source, message ->
        if (source == null && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            failure("Mikrofon izni kapatıldı.")
        } else LiveSession.update(id) { state ->
            if (source == null) state.copy(status = LiveStatus.INTERRUPTED, note = message, voice = false, rmsDb = -90f)
            else state.copy(status = LiveStatus.LISTENING, note = "", source = MicSources.label(source) + " · " + message)
        }
    }
    @Volatile private var heat = PowerManager.THERMAL_STATUS_NONE

    fun record() {
        var indexThread: Thread? = null
        var translationThread: Thread? = null
        val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DraBornTranslate:LiveAudio")
        try {
            if (closed.get()) return
            val speech = LiveModels.choose(context, initial)
                ?: throw IllegalStateException("Yapay Zekâ Modelleri ekranından bir konuşma modeli indir.")
            if (!LiveModels.verify(context, speech, closed::get)) {
                if (closed.get()) return
                throw IllegalStateException("Konuşma modeli doğrulanamadı. Yapay Zekâ Modelleri’nden yeniden indir.")
            }
            if (closed.get()) return
            wake.setReferenceCounted(false)
            wake.acquire(WAKE_INTERVAL)
            var renewal = SystemClock.elapsedRealtime() + WAKE_INTERVAL - 60_000
            indexThread = Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                runCatching { archive.prepare(closed::get) }.onFailure {
                    if (!closed.get()) LiveSession.update(id) { state ->
                        if (state.note.isEmpty()) state.copy(note = "Görev dizini açılamadı. Canlı çeviri devam ediyor.") else state
                    }
                }
            }, "DraBorn-live-archive").also { it.start() }
            GameTranslatorEngine.primeConsoleModel(context)
            val recorder: LiveSpeech = if (speech.kind == "moonshine") {
                MoonshineSpeech(context, speech, initial, ::offer, ::skip, ::reject, failure)
            } else StreamingSpeech(context, speech, initial, ::offer)
            recorder.use { decoder ->
                if (closed.get()) return
                LiveSession.update(id) { it.copy(activeModel = speech.title) }
                translationThread = Thread({
                    try {
                        contextual.prepare()
                        translate()
                    } catch (error: Exception) {
                        if (!closed.get()) failure(error.localizedMessage ?: "Çeviri işleyicisi durdu.")
                    } finally {
                        contextual.release()
                        punctuation.close()
                    }
                }, "DraBorn-live-translation").also { it.start() }
                microphone.start(initial.microphone?.source)
                var lastMeter = 0L
                var lastHeat = 0L
                while (!closed.get()) {
                    val now = SystemClock.elapsedRealtime()
                    if (now >= renewal) {
                        wake.acquire(WAKE_INTERVAL)
                        renewal = now + WAKE_INTERVAL - 60_000
                    }
                    if (now - lastHeat >= 1600) {
                        lastHeat = now
                        heat = power.currentThermalStatus
                    }
                    val frame = microphone.next() ?: continue
                    val progress = decoder.push(frame, heat)
                    if (now - lastMeter >= 95) {
                        lastMeter = now
                        LiveSession.update(id) { state ->
                            state.copy(rmsDb = frame.db, clipped = frame.clipped, voice = progress.talking,
                                stableEnglish = progress.stable, onsetMs = progress.onsetMs, firstPartialMs = progress.firstPartialMs,
                                lostFrames = microphone.lostFrames, thermal = thermalLabel(heat))
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!closed.get()) failure(error.localizedMessage ?: "Canlı ses motoru başlatılamadı.")
        } catch (_: LinkageError) {
            if (!closed.get()) failure("Bu cihazda canlı konuşma motoru yüklenemedi.")
        } finally {
            close()
            if (wake.isHeld) wake.release()
            runCatching { microphone.await() }
            translationThread?.interrupt()
            runCatching { translationThread?.join(2800) }
            archive.close()
            runCatching { indexThread?.join(500) }
        }
    }

    private fun offer(phrase: SpeechPhrase) {
        if (closed.get() || pending.offer(phrase)) return
        if (pending.poll() != null) skip()
        if (!closed.get() && !pending.offer(phrase)) skip()
    }

    private fun skip() {
        LiveSession.update(id) { it.copy(skipped = it.skipped + 1) }
    }

    private fun reject() {
        LiveSession.update(id) { it.copy(filtered = it.filtered + 1) }
    }

    private fun translate() {
        val translation = ContextTranslation(initial.mode, { line ->
            if (line.lastOrNull()?.let { it in ".?!" } == true) line else punctuation.restore(line)
        }, { source, background ->
            contextual.translate(source, background, heat, pending.size)
        }) { text, width ->
            val budget = if (pending.size >= 2) 1100L else when (initial.mode) {
                LiveMode.FAST -> 1450L
                LiveMode.BALANCED -> 1850L
                LiveMode.QUALITY -> 2400L
            }
            GameTranslatorEngine.liveConsoleTranslation(context, text, width, budget)
        }
        val utterances = SpokenUtterances()
        var previous: LiveCaption? = null
        LiveHistory(context).use { history ->
            while (!closed.get()) {
                val phrase = pending.poll(160, TimeUnit.MILLISECONDS)
                val now = SystemClock.elapsedRealtime()
                if (phrase == null) {
                    utterances.expire(now, LiveSession.value.voice)
                    val expired = utterances.takeRejected()
                    if (expired > 0) LiveSession.update(id) { it.copy(filtered = it.filtered + expired) }
                    continue
                }
                val age = now - phrase.endMs
                // A valid line can still catch up when it is the only line waiting.
                if (phrase.endMs <= (previous?.endMs ?: 0L) || (age > 4200L && pending.isNotEmpty())) {
                    skip()
                    continue
                }
                val english = LiveLanguage.clean(phrase.text)
                if (english == null) {
                    if (phrase.direct) reject() else review(phrase, age)
                    continue
                }
                if (!phrase.direct && !phrase.reviewed && (phrase.brokenStart ||
                        !SpeechEvidence.recognized(english, phrase.probability, phrase.voicedFrames,
                            phrase.strongFrames, phrase.peakVoice))) {
                    review(phrase, age)
                    continue
                }
                LiveSession.update(id) { it.copy(recognized = it.recognized + 1) }
                val complete = utterances.accept(english, phrase.startMs, phrase.endMs, phrase.continuation, phrase.cutOff,
                    finalEndpoint = phrase.direct && !phrase.cutOff)
                val expired = utterances.takeRejected()
                if (expired > 0) LiveSession.update(id) { it.copy(filtered = it.filtered + expired) }
                if (complete == null) continue
                val source = if (phrase.continuation && !complete.joined && previous != null)
                    DialogueEvidence.trimOverlap(previous.english, complete.text) else complete.text
                if (source.isBlank()) continue
                val reliable = if (phrase.direct) phrase.strongFrames >= 4 && phrase.peakVoice >= .62f
                    else SpeechEvidence.mayUpdateMission(phrase.probability, phrase.strongFrames, phrase.peakVoice)
                val options = settings.options()
                val startedLookup = SystemClock.elapsedRealtime()
                val hit = if (reliable) archive.query(source, options, reliable = true, exactOnly = phrase.direct) else null
                val lookupMs = SystemClock.elapsedRealtime() - startedLookup
                if (closed.get()) break
                val startedTranslation = SystemClock.elapsedRealtime()
                val meaning = LiveMeaning(source)
                val archived = hit?.turkish?.takeIf(meaning::accepts)
                val title = archived ?: runCatching {
                    translation.translate(source, hit?.scene, complete.startMs)
                }.getOrNull()
                val engine = if (archived != null) "GTA 6 arşivi" else translation.activeEngine
                val inferenceMs = SystemClock.elapsedRealtime() - startedTranslation
                if (closed.get()) break
                translation.remember(source, phrase.endMs)
                if (title.isNullOrBlank()) {
                    reject()
                    continue
                }
                val cue = LiveCaption(source, title, hit?.speaker, hit?.portrait, hit?.mission, hit?.missionEnglish,
                    hit?.scene, archived != null, System.currentTimeMillis(), complete.startMs, phrase.endMs, sessionTime)
                player.enqueue(cue, lookupMs, inferenceMs, engine)
                previous = cue
                if (options.saveHistory) runCatching { history.save(cue) }.onFailure {
                    LiveSession.update(id) { it.copy(note = "Konuşma geçmişi kaydedilemedi.") }
                }
            }
        }
    }

    private fun review(phrase: SpeechPhrase, age: Long) {
        if (closed.get() || phrase.raw.size < LIVE_SAMPLE_RATE / 3 || phrase.peakVoice < .43f ||
            initial.mode == LiveMode.FAST || pending.isNotEmpty() || !canVerify(heat, age) ||
            !reviewing.compareAndSet(false, true)) {
            reject()
            return
        }
        try {
            reviewer.execute {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                try {
                    if (closed.get()) return@execute
                    val verified = if (music.isLikelySong(phrase.raw)) null else whisper.verify(phrase.raw)
                    if (closed.get()) return@execute
                    // The main queue keeps later subtitles moving while uncertain audio is checked.
                    if (verified == null) reject()
                    else if (pending.isNotEmpty()) skip()
                    else offer(phrase.copy(text = verified, raw = FloatArray(0), reviewed = true))
                } catch (_: Exception) {
                    if (!closed.get()) reject()
                } finally {
                    reviewing.set(false)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            reviewing.set(false)
        }
    }

    private fun canVerify(thermal: Int, delay: Long): Boolean {
        if (thermal >= PowerManager.THERMAL_STATUS_MODERATE || delay > 850) return false
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return !info.lowMemory && info.availMem >= 650L * 1024 * 1024
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            microphone.close()
            contextual.stop()
            whisper.cancel()
            reviewer.execute {
                whisper.release()
                music.close()
            }
            reviewer.shutdown()
            player.close()
            pending.clear()
        }
    }

    private fun thermalLabel(thermal: Int) = when {
        thermal >= PowerManager.THERMAL_STATUS_SEVERE -> "Yük azaltıldı"
        thermal >= PowerManager.THERMAL_STATUS_MODERATE -> "Isınıyor"
        else -> "Normal"
    }

    companion object { private const val WAKE_INTERVAL = 30L * 60 * 1000 }
}

private class WhisperVerifier(private val context: Context) {
    private val lock = Any()
    private var handle = 0L
    private var ended = false
    private var failed = false

    fun verify(audio: FloatArray): String? {
        val opened = synchronized(lock) { if (ended || failed) return null else handle }
        val active = if (opened != 0L) opened else {
            val new = runCatching { WhisperClipNative.open(context.assets) }.getOrDefault(0L)
            synchronized(lock) {
                if (ended || new == 0L) {
                    if (new != 0L) WhisperClipNative.close(new)
                    failed = new == 0L
                    return null
                }
                handle = new
                new
            }
        }
        val threads = if (Runtime.getRuntime().availableProcessors() >= 6) 2 else 1
        val response = runCatching { WhisperClipNative.read(active, audio, threads) }.getOrNull() ?: return null
        return LiveLanguage.clean(response.toString(Charsets.UTF_8).lineSequence().mapNotNull {
            it.split('\t', limit = 3).getOrNull(2)?.trim()
        }.joinToString(" "))
    }

    fun cancel() = synchronized(lock) {
        ended = true
        if (handle != 0L) WhisperClipNative.stop(handle)
    }

    fun release() = synchronized(lock) {
        if (handle != 0L) WhisperClipNative.close(handle)
        handle = 0L
    }
}
