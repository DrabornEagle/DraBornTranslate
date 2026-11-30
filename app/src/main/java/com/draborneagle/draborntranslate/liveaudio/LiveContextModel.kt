// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.io.File

internal object LiveMtNative {
    val supported by lazy { runCatching { System.loadLibrary("draborn_live_mt") }.isSuccess }
    external fun open(model: String, threads: Int): Long
    external fun read(handle: Long, input: ByteArray, limit: Int, budgetMs: Int, raw: Boolean): ByteArray?
    external fun stop(handle: Long)
    external fun close(handle: Long)
}

internal class LiveContextModel(private val context: Context, private val options: LiveOptions) {
    private val lock = Any()
    private var handle = 0L
    @Volatile private var stopped = false
    private var readyAfter = 0L

    fun prepare() {
        if (!options.contextualTranslation || options.mode == LiveMode.FAST) return
        val model = LiveModels.contextual(context) ?: return
        if (!LiveModels.available(context, model) || !LiveModels.compatible(context, model)) return
        val memory = LiveModels.memory(context)
        if (memory.lowMemory || memory.availMem < 1500L * 1024 * 1024 ||
            LiveModels.thermal(context) >= PowerManager.THERMAL_STATUS_MODERATE) return

        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            if (!LiveMtNative.supported || !LiveModels.verify(context, model) { stopped } || stopped) return@Thread
            val file = File(LiveModels.directory(context, model), model.files.single().name)
            val threads = if (Runtime.getRuntime().availableProcessors() >= 6) 4 else 2
            val opened = runCatching { LiveMtNative.open(file.absolutePath, threads) }.getOrDefault(0)
            synchronized(lock) {
                if (opened != 0L && stopped) LiveMtNative.close(opened) else handle = opened
            }
        }, "DraBorn-live-MT-load").start()
    }

    fun translate(source: String, background: String?, heat: Int, queued: Int): String? {
        val maximum = if (options.mode == LiveMode.QUALITY) 3550 else 2050
        if (stopped || queued >= 2 || heat >= PowerManager.THERMAL_STATUS_MODERATE ||
            SystemClock.elapsedRealtime() < readyAfter) return null
        val active = synchronized(lock) { handle }
        if (active == 0L) return null
        val memory = LiveModels.memory(context)
        if (memory.lowMemory || memory.availMem < 300L * 1024 * 1024) return null
        val prompt = DialoguePrompt.content(source, background)
        val limit = (source.length / 2 + 14).coerceIn(18, 96)
        val started = SystemClock.elapsedRealtime()
        val result = runCatching { LiveMtNative.read(active, prompt.toByteArray(Charsets.UTF_8), limit, maximum, false) }
            .getOrNull()?.toString(Charsets.UTF_8)
        if (result == null && SystemClock.elapsedRealtime() - started >= maximum - 100) {
            readyAfter = SystemClock.elapsedRealtime() + 4500
        }
        return result?.let { DialoguePrompt.subtitle(it, source, background) }
    }

    // Only the translator thread calls release, after the native read returns.
    fun stop() = synchronized(lock) {
        stopped = true
        if (handle != 0L) LiveMtNative.stop(handle)
    }

    fun release() = synchronized(lock) {
        stopped = true
        if (handle != 0L) LiveMtNative.close(handle)
        handle = 0L
    }
}
