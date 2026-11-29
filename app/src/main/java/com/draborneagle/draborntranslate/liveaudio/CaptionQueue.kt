// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

internal class CaptionQueue(private val context: Context, private val run: Long, private val settings: LiveSettings) : AutoCloseable {
    private data class Page(val cue: LiveCaption, val first: Boolean, val lookupMs: Long, val skipped: Long)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Page>()
    private var opened = 0L
    private var finish = 0L
    @Volatile private var closed = false
    private val next = Runnable(::advance)

    fun enqueue(cue: LiveCaption, archiveMs: Long, skipped: Long) = main.post {
        if (closed) return@post
        val style = settings.caption()
        val metrics = context.resources.displayMetrics
        val screenDp = minOf(metrics.widthPixels, metrics.heightPixels) / metrics.density - 48
        val line = screenDp / (style.size * .48f)
        val limit = (style.maxLines * line).toInt().coerceIn(14, 145)
        val pages = pages(cue.turkish, limit)
        val englishPages = if (pages.size == 1) listOf(cue.english) else pages(cue.english, limit)
        val now = SystemClock.elapsedRealtime()
        if (now - cue.endMs > 5500) return@post
        while (queue.size >= 3) queue.removeFirst()
        pages.forEachIndexed { index, piece ->
            queue.addLast(Page(cue.copy(turkish = piece, english = englishPages.getOrNull(index).orEmpty()),
                index == 0, archiveMs, skipped))
        }
        main.removeCallbacks(next)
        if (opened == 0L || now >= finish) advance()
        else {
            val soon = minOf(finish, maxOf(now + 40, opened + 1450))
            main.postDelayed(next, (soon - now).coerceAtLeast(0))
        }
    }

    private fun advance() {
        if (closed) return
        val page = queue.removeFirstOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        val style = settings.caption()
        opened = now
        val spoken = if (queue.firstOrNull()?.cue?.startMs == page.cue.startMs) 0L else page.cue.endMs - page.cue.startMs
        finish = now + style.timeFor(page.cue.turkish, spoken)
        LiveSession.update(run) { state ->
            state.copy(caption = page.cue, visibleUntil = finish,
                mission = page.cue.mission ?: state.mission, missionEnglish = page.cue.missionEnglish ?: state.missionEnglish,
                scene = page.cue.scene ?: state.scene, archiveMs = page.lookupMs,
                fromStartMs = if (page.first) now - page.cue.startMs else state.fromStartMs,
                fromEndMs = if (page.first) now - page.cue.endMs else state.fromEndMs,
                note = if (page.skipped > 0) page.skipped.toString() + " gecikmiş ifade atlandı." else state.note)
        }
        if (queue.isNotEmpty()) main.postDelayed(next, minOf(finish - now, if (queue.size >= 3) 1650 else Long.MAX_VALUE))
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
