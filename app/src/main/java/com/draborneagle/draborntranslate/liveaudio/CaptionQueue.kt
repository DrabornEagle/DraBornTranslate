// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

internal class CaptionQueue(private val context: Context, private val run: Long, private val settings: LiveSettings) : AutoCloseable {
    private data class Page(val cue: LiveCaption, val first: Boolean, val lookupMs: Long, val inferenceMs: Long, val engine: String)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Page>()
    private var opened = 0L
    private var finish = 0L
    private var minimumHold = 0L
    private var shownStart = 0L
    @Volatile private var closed = false
    private val next = Runnable(::advance)

    fun enqueue(cue: LiveCaption, archiveMs: Long, inferenceMs: Long, engine: String) = main.post {
        if (closed) return@post
        val style = settings.caption()
        val metrics = context.resources.displayMetrics
        val screenDp = minOf(metrics.widthPixels, metrics.heightPixels) / metrics.density - 48
        val line = screenDp / (style.size * .48f)
        val limit = (style.maxLines * line).toInt().coerceIn(14, 145)
        val pages = pages(cue.turkish, limit)
        val englishPages = if (pages.size == 1) listOf(cue.english) else pages(cue.english, limit)
        val now = SystemClock.elapsedRealtime()
        while (queue.isNotEmpty() && (queue.count { it.first } >= 4 || now - queue.first().cue.endMs > 4200L)) {
            val older = queue.first().cue.startMs
            var skipped = false
            while (queue.firstOrNull()?.cue?.startMs == older) {
                skipped = queue.removeFirst().first || skipped
            }
            if (skipped) LiveSession.update(run) { it.copy(skipped = it.skipped + 1) }
        }
        pages.forEachIndexed { index, piece ->
            queue.addLast(Page(cue.copy(turkish = piece, english = englishPages.getOrNull(index).orEmpty()),
                index == 0, archiveMs, inferenceMs, engine))
        }
        schedule()
    }

    private fun schedule() {
        if (queue.isEmpty()) return
        main.removeCallbacks(next)
        val now = SystemClock.elapsedRealtime()
        val target = if (queue.none { it.cue.startMs != shownStart }) finish else minOf(finish, opened + minimumHold)
        if (opened == 0L || now >= target) advance()
        else main.postDelayed(next, target - now)
    }

    private fun advance() {
        if (closed) return
        val page = queue.removeFirstOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        val style = settings.caption()
        opened = now
        shownStart = page.cue.startMs
        minimumHold = liveCaptionReadingMs(page.cue.turkish.length)
        val spoken = if (queue.firstOrNull()?.cue?.startMs == page.cue.startMs) 0L else page.cue.endMs - page.cue.startMs
        finish = now + style.timeFor(page.cue.turkish, spoken)
        LiveSession.update(run) { state ->
            state.copy(caption = page.cue, visibleUntil = finish,
                mission = page.cue.mission ?: state.mission, missionEnglish = page.cue.missionEnglish ?: state.missionEnglish,
                scene = page.cue.scene ?: state.scene, archiveMs = page.lookupMs, inferenceMs = page.inferenceMs,
                activeTranslation = page.engine,
                fromStartMs = if (page.first) now - page.cue.startMs else state.fromStartMs,
                fromEndMs = if (page.first) now - page.cue.endMs else state.fromEndMs,
                note = if (state.status == LiveStatus.LISTENING) "" else state.note)
        }
        schedule()
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
    }

    private fun pages(text: String, limit: Int): List<String> {
        val parts = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.length > limit) {
            val options = remaining.take(limit + 1)
            val punctuation = options.indexOfLast { it == '.' || it == '?' || it == '!' || it == ',' }
            val gap = options.lastIndexOf(' ')
            val index = when {
                punctuation >= limit / 2 -> punctuation + 1
                gap >= limit / 2 -> gap
                else -> limit
            }
            parts.add(remaining.substring(0, index).trim())
            remaining = remaining.substring(index).trimStart()
        }
        if (remaining.isNotEmpty()) parts.add(remaining)
        return parts
    }
}
