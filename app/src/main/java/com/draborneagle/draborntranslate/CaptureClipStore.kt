// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

internal enum class ClipStage { IDLE, QUEUED, AUDIO, OCR, TRANSLATING, READY, EMPTY, FAILED }

internal data class ClipStatus(
    val stage: ClipStage, val progress: Int = 0, val count: Int = 0, val revision: Long = 0,
) {
    val working: Boolean get() = stage in ClipStage.QUEUED..ClipStage.TRANSLATING

    fun label(automatic: Boolean): String = when (stage) {
        ClipStage.IDLE -> if (automatic) "Sırada" else "Türkçeye çevirmek için aç"
        ClipStage.QUEUED -> "Klip sırada"
        ClipStage.AUDIO -> "Konuşmalar okunuyor · %$progress"
        ClipStage.OCR -> "Seçili alanlar okunuyor · %$progress"
        ClipStage.TRANSLATING -> "Türkçeye çevriliyor · %$progress"
        ClipStage.READY -> "$count Türkçe metin"
        ClipStage.EMPTY -> "Çevrilebilir metin bulunamadı"
        ClipStage.FAILED -> "Çeviri tamamlanamadı"
    }
}

internal object CaptureClipStore {
    private const val MAX_CACHED = 120
    private val queue = Executors.newSingleThreadExecutor()
    private val processor = ReentrantLock(true)
    private val running = ConcurrentHashMap<ClipKey, Work>()

    private data class ClipKey(val capture: String, val revision: Long)

    private class Work(
        val key: ClipKey, val options: ClipOptions, val cancellation: CancellationSignal,
    ) {
        @Volatile var status = ClipStatus(ClipStage.QUEUED, revision = key.revision)
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("capture-clips-v2", Context.MODE_PRIVATE)

    fun configuration(context: Context, clip: SavedCapture): ClipConfiguration =
        ClipOptions.decode(preferences(context).getString("areas-${clip.key}", null))

    fun status(context: Context, clip: SavedCapture): ClipStatus {
        val revision = configuration(context, clip).revision
        running[ClipKey(clip.key, revision)]?.let { return it.status }
        val prefs = preferences(context)
        if (prefs.getLong("lens-finished-${clip.key}", -1) == revision && file(context, clip).baseFile.isFile) {
            val count = prefs.getInt("lens-result-${clip.key}", -1)
            val stage = when {
                count > 0 -> ClipStage.READY
                count == 0 -> ClipStage.EMPTY
                else -> ClipStage.FAILED
            }
            return ClipStatus(stage, count = count.coerceAtLeast(0), revision = revision)
        }
        val stage = if (prefs.contains("lens-retry-${clip.key}")) ClipStage.FAILED else ClipStage.IDLE
        return ClipStatus(stage, revision = revision)
    }

    fun eligible(context: Context, clip: SavedCapture): Boolean {
        val state = status(context, clip)
        return state.stage == ClipStage.IDLE || state.stage == ClipStage.FAILED &&
            preferences(context).getLong("lens-retry-${clip.key}", 0L) in 1..System.currentTimeMillis()
    }

    fun read(context: Context, clip: SavedCapture): ClipTranscript? = runCatching {
        val payload = JSONObject(file(context, clip).readFully().toString(Charsets.UTF_8))
        if (payload.getLong("revision") != configuration(context, clip).revision) return null
        val rows = payload.getJSONArray("rows")
        val cues = (0 until rows.length()).map { index ->
            val row = rows.getJSONArray(index)
            decodeCue(row)
        }
        ClipTranscript(cues, payload.optBoolean("audioFailed"), payload.optBoolean("screenFailed"))
    }.getOrNull()

    fun retranslate(context: Context, clip: SavedCapture, options: ClipOptions) {
        check(options.usable)
        val obsolete = synchronized(this) {
            val revision = configuration(context, clip).revision
            preferences(context).edit().putString("areas-${clip.key}", options.encode(revision + 1))
                .remove("lens-retry-${clip.key}").apply()
            running[ClipKey(clip.key, revision)]
        }
        obsolete?.cancellation?.cancel()
        request(context, clip)
    }

    fun request(context: Context, clip: SavedCapture) {
        val app = context.applicationContext
        val work = claim(app, clip, CancellationSignal()) ?: return
        queue.execute { process(app, clip, work) }
    }

    fun run(context: Context, clip: SavedCapture, cancel: CancellationSignal): Boolean {
        val work = claim(context, clip, cancel, automatic = true) ?: return false
        return process(context.applicationContext, clip, work)
    }

    @Synchronized
    private fun claim(
        context: Context, clip: SavedCapture, cancel: CancellationSignal, automatic: Boolean = false,
    ): Work? {
        if (automatic && !eligible(context, clip)) return null
        val config = configuration(context, clip)
        val work = Work(ClipKey(clip.key, config.revision), config.options, cancel)
        if (running.putIfAbsent(work.key, work) != null) return null
        CaptureInbox.notifyChanged()
        return work
    }

    private fun process(context: Context, clip: SavedCapture, work: Work): Boolean {
        val cancel = work.cancellation
        return try {
            while (!processor.tryLock(300, TimeUnit.MILLISECONDS)) cancel.throwIfCanceled()
            try {
                cancel.throwIfCanceled()
                val result = CaptureClipTranscript.read(context, clip, work.options, cancel) { stage, progress ->
                    val previous = work.status
                    if (previous.stage != stage || progress - previous.progress >= 2) {
                        work.status = ClipStatus(stage, progress, revision = work.key.revision)
                        CaptureInbox.notifyChanged()
                    }
                }
                cancel.throwIfCanceled()
                save(context, clip, work, result)
            } finally {
                processor.unlock()
            }
        } catch (error: OperationCanceledException) {
            if (!cancel.isCanceled) retry(context, clip, work, error)
            false
        } catch (error: Exception) {
            if (!cancel.isCanceled) retry(context, clip, work, error)
            false
        } catch (error: LinkageError) {
            if (!cancel.isCanceled) retry(context, clip, work, error)
            false
        } finally {
            running.remove(work.key, work)
            CaptureInbox.notifyChanged()
        }
    }

    @Synchronized
    private fun retry(context: Context, clip: SavedCapture, work: Work, error: Throwable) {
        if (configuration(context, clip).revision != work.key.revision) return
        Log.w("DraBornClips", "Klip çevirisi tamamlanamadı.", error)
        preferences(context).edit().putLong("lens-retry-${clip.key}", System.currentTimeMillis() + 30 * 60_000L).apply()
    }

    @Synchronized
    private fun save(context: Context, clip: SavedCapture, work: Work, transcript: ClipTranscript): Boolean {
        if (work.cancellation.isCanceled || configuration(context, clip).revision != work.key.revision) return false
        val target = file(context, clip)
        target.baseFile.parentFile?.mkdirs()
        val rows = JSONArray()
        for (cue in transcript.cues) {
            rows.put(encodeCue(cue))
        }
        val document = JSONObject().put("revision", work.key.revision).put("rows", rows)
            .put("audioFailed", transcript.audioFailed).put("screenFailed", transcript.screenFailed).toString()
        val stream = target.startWrite()
        try {
            stream.write(document.toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        } catch (failure: Exception) {
            target.failWrite(stream)
            throw failure
        }
        val count = transcript.translatedCount
        val failed = count == 0 && (transcript.cues.isNotEmpty() || transcript.audioFailed || transcript.screenFailed)
        val prefs = preferences(context).edit().putLong("lens-finished-${clip.key}", work.key.revision)
            .putInt("lens-result-${clip.key}", if (failed) -1 else count).remove("lens-retry-${clip.key}")
        target.baseFile.parentFile?.listFiles { file -> file.extension == "json" }
            ?.sortedByDescending(File::lastModified)?.drop(MAX_CACHED)?.forEach {
                if (it.delete()) prefs.remove("lens-result-${it.nameWithoutExtension}").remove("lens-finished-${it.nameWithoutExtension}")
            }
        prefs.apply()
        return count > 0
    }

    internal fun encodeCue(cue: ClipText): JSONArray {
        val positions = JSONArray()
        cue.anchors.forEach { positions.put(it.encode()) }
        return JSONArray().put(cue.start).put(cue.end).put(cue.original).put(cue.origin.name)
            .put(cue.turkish.orEmpty()).put(positions)
    }

    internal fun decodeCue(row: JSONArray): ClipText {
        val start = row.getLong(0)
        val end = row.getLong(1)
        val positions = row.optJSONArray(5)
        val anchors = if (positions == null) emptyList() else (0 until positions.length()).mapNotNull { index ->
            ClipAnchor.decode(positions.getJSONArray(index))?.takeIf { it.timeMs in start until end }
        }.distinctBy(ClipAnchor::timeMs).sortedBy(ClipAnchor::timeMs)
        return ClipText(start, end, row.getString(2), ClipOrigin.valueOf(row.getString(3)),
            row.optString(4).ifBlank { null }, anchors)
    }

    private fun file(context: Context, clip: SavedCapture) =
        AtomicFile(File(context.filesDir, "capture-clips-v3/${clip.key}.json"))
}
