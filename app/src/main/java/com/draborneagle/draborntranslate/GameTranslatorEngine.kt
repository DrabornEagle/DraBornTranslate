// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.draborneagle.draborntranslate.camera.CameraSpeakers
import com.draborneagle.draborntranslate.camera.captionTranslationMatches
import com.draborneagle.draborntranslate.liveaudio.LiveMeaning
import com.gametranslator.gametranslator_mobile.core.GamePackLibrary
import com.gametranslator.gametranslator_mobile.core.PackLookup
import com.gametranslator.gametranslator_mobile.core.PackTranslation
import com.gametranslator.gametranslator_mobile.core.TextMatch
import com.gametranslator.gametranslator_mobile.core.UiPrompts
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask

internal class GameTranslatorEngine(
    context: Context,
    private val profile: GameReadingProfile = GameReadingProfile.GENERAL,
) : CaptionTranslator {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private val cameraSpeakers by lazy {
        val catalog = runCatching { GtaMissionStore.catalog(app) }.getOrNull()
        CameraSpeakers(catalog?.missions.orEmpty().flatMap { listOfNotNull(it.giver) + it.characters })
    }

    override fun prepare(done: (Boolean) -> Unit) {
        if (closed) return
        packExecutor.execute {
            val ready = runCatching { ImportedGamePack.library(app, profile).warmUp() }
                .onFailure { Log.w(TAG, "Oyun paketi açılamadı", it) }.isSuccess
            if (!closed) main.post { if (!closed) done(ready) }
        }
        submit(priority = 2) {
            runCatching { model(app) }.onFailure { Log.w(TAG, "Türkçe model açılamadı", it) }
        }
    }

    fun lookupPack(input: TranslationInput, done: (TranslationReply?) -> Unit) {
        if (closed) return
        packExecutor.execute {
            if (closed) return@execute
            val result = runCatching {
                val library = ImportedGamePack.library(app, profile)
                val exact = exactPack(library, input.text)
                val match = exact ?: PackTranslation.match(library, input.text)
                    ?.takeIf { candidate ->
                        TextMatch.endsQuestion(input.text) == TextMatch.endsQuestion(candidate.text)
                    }
                match?.text?.trim()?.takeIf(String::isNotEmpty)?.let {
                    TranslationReply(it, fromPack = true, packId = match.packId ?: library.searchScope)
                }
            }.getOrNull()
            main.post { if (!closed) done(result) }
        }
    }

    override fun translate(input: TranslationInput, done: (TranslationReply) -> Unit) {
        lookupPack(input) { known ->
            if (known != null) done(known) else translateFallback(input, done)
        }
    }

    fun translateCaption(
        input: TranslationInput,
        current: () -> Boolean,
        done: (TranslationReply) -> Unit,
        inferredPunctuation: Boolean = false,
    ) {
        fun wanted() = !closed && current()
        fun matches(source: String, turkish: String) =
            captionTranslationMatches(source, turkish, verifyQuestion = !inferredPunctuation)
        fun complete(reply: TranslationReply = TranslationReply()) {
            main.post { if (!closed) done(reply) }
        }
        packExecutor.execute {
            if (!wanted()) {
                complete()
                return@execute
            }
            val subtitle = input.readingArea == ReadingArea.SUBTITLES
            val source = if (subtitle && !inferredPunctuation) cameraSpeakers.repair(input.text) else input.text
            val needsContext = !input.previousSubtitle.isNullOrBlank() && DialogueContext.mightNeedPrevious(source)
            val hud = if (input.readingArea == ReadingArea.GAME_TEXT) UiPrompts.translate(source) else null
            if (hud != null) {
                complete(TranslationReply(text = hud))
                return@execute
            }
            val library = runCatching { ImportedGamePack.library(app, profile) }.getOrNull()
            val match = if (needsContext || library == null) null else runCatching {
                val exact = exactPack(library, source)?.takeIf { matches(source, it.text) }
                // The fuzzy index is tuned to optical character errors. Speech has its own mission lookup.
                exact ?: if (subtitle && !inferredPunctuation && TextMatch.normalize(source).count { it == ' ' } >= 3) {
                    PackTranslation.match(library, source)?.takeIf { matches(source, it.text) }
                } else null
            }.getOrNull()
            if (match != null) {
                complete(TranslationReply(Gta6Profile.localizeSpeaker(match.text), fromPack = true,
                    packId = match.packId ?: library?.searchScope))
                return@execute
            }
            submit(priority = if (subtitle) 0 else 1) {
                if (!wanted()) {
                    complete()
                    return@submit
                }
                val reply = runCatching {
                    val pipeline = GameTranslationPipeline(
                        packLookup = { text ->
                            if (needsContext && DialogueContext.mightNeedPrevious(text)) null
                            else library?.let { exactPack(it, text) }?.takeIf { matches(text, it.text) }
                        },
                        model = { text -> if (wanted()) translateCaptionSentence(app, text) { !wanted() } else null },
                    )
                    val translated = pipeline.translate(input.copy(text = source)).text
                        ?.takeIf { matches(source, it) }
                        ?.let(Gta6Profile::localizeSpeaker)
                    TranslationReply(text = translated)
                }.onFailure { Log.w(TAG, "Canlı altyazı çevrilemedi", it) }.getOrDefault(TranslationReply())
                complete(reply)
            }
        }
    }

    fun translateFallback(input: TranslationInput, done: (TranslationReply) -> Unit) {
        if (closed) return
        submit(priority = if (input.readingArea == ReadingArea.SUBTITLES) 0 else 1) {
            if (!closed) {
                val pipeline = GameTranslationPipeline(
                    packLookup = { text -> PackTranslation.match(ImportedGamePack.library(app, profile), text) },
                    model = { text -> model(app).translate(text) },
                )
                val reply = runCatching { pipeline.translate(input) }
                    .onFailure { Log.w(TAG, "Yazı çevrilemedi", it) }.getOrDefault(TranslationReply())
                main.post {
                    if (!closed) done(if (reply.text != null) reply else TranslationReply(issue = "Metin çevrilemedi."))
                }
            }
        }
    }

    override fun close() {
        closed = true
    }

    private class TranslationJob(val priority: Int, val order: Long, val runJob: () -> Unit) :
        Runnable, Comparable<TranslationJob> {
        override fun run() = runJob()
        override fun compareTo(other: TranslationJob): Int =
            compareValuesBy(this, other, TranslationJob::priority, TranslationJob::order)
    }

    companion object {
        private fun exactPack(library: GamePackLibrary, text: String) = PackTranslation.match(text) { line ->
            PackLookup.match(line, find = library::find)
        }

        private val packExecutor = Executors.newSingleThreadExecutor()
        private val sequence = AtomicLong()
        private val inference = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, PriorityBlockingQueue())
        private var sharedModel: TozTranslationModel? = null
        // The inference executor owns the cache. The key includes any context expanded by the pipeline.
        private val captionSentences = object : LinkedHashMap<String, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 96
        }

        private fun translateCaptionSentence(context: Context, text: String, cancelled: () -> Boolean): String? {
            captionSentences[text]?.let { return it }
            val meaning = LiveMeaning(text, preserveNames = false)
            return model(context).translateDialogue(text, 4, meaning::accepts, cancelled)?.also {
                if (!cancelled()) captionSentences[text] = it
            }
        }

        private fun submit(priority: Int, task: () -> Unit) {
            inference.execute(TranslationJob(priority, sequence.getAndIncrement(), task))
        }

        internal fun primeConsoleModel(context: Context) {
            val app = context.applicationContext
            submit(2) {
                runCatching { model(app) }.onFailure { Log.w(TAG, "Türkçe model açılamadı", it) }
            }
        }

        internal fun consoleTranslation(context: Context, text: String): String? {
            val work = FutureTask(Callable { model(context.applicationContext).translate(text) })
            submit(0) { work.run() }
            return runCatching { work.get(15, TimeUnit.SECONDS) }.getOrElse {
                work.cancel(false)
                null
            }
        }

        // The ONNX session is shared by live captions, Odak and the local capture inbox.
        private fun model(context: Context): TozTranslationModel =
            sharedModel ?: TozTranslationModel(unpackModel(context)).also { sharedModel = it }

        private const val TAG = "DraBornTranslate"
        private val modelFiles = mapOf(
            "encoder_q8.onnx" to 52_533_066L,
            "decoder_q8.onnx" to 55_974_004L,
            "tokenizer.model" to 830_090L,
        )

        private fun unpackModel(context: Context): File = synchronized(modelFiles) {
            val dir = File(context.noBackupFilesDir, "toz-q8-6476d3e")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Model klasörü oluşturulamadı.")
            for ((name, size) in modelFiles) {
                val target = File(dir, name)
                if (target.length() == size) continue
                val temporary = File.createTempFile("toz-", ".part", dir)
                try {
                    context.assets.open("toz/$name").use { input ->
                        temporary.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
                    }
                    if (temporary.length() != size || !temporary.renameTo(target)) {
                        throw IOException("Model dosyası hazırlanamadı: $name")
                    }
                } finally {
                    temporary.delete()
                }
            }
            dir
        }
    }
}
