// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.util.JsonReader
import android.util.JsonToken
import com.gametranslator.gametranslator_mobile.core.GamePack
import com.gametranslator.gametranslator_mobile.core.PackKey
import com.gametranslator.gametranslator_mobile.core.TextMatch
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

internal enum class ClipOrigin { AUDIO, SUBTITLE, SCREEN }

internal data class ClipText(
    val start: Long, val end: Long, val original: String, val origin: ClipOrigin, val turkish: String? = null,
    val anchors: List<ClipAnchor> = emptyList(),
)

internal data class ClipTranscript(
    val cues: List<ClipText>, val audioFailed: Boolean, val screenFailed: Boolean,
) {
    val translatedCount: Int get() = cues.count { !it.turkish.isNullOrBlank() }
}

internal object ClipTextQuality {
    private val buttonMarks = Regex("""\s+(?:[○◯×✕□△◁|]|[oOxX0]?\)|[\[\](){}])(?=\s|$)""")
    private val controllerNames = setOf("select", "back", "cancel", "confirm", "skip", "close", "return",
        "ok", "a", "b", "x", "y", "l1", "r1", "rb", "lb", "lt", "rt")
    private val spaces = Regex("""\s+""")
    private val menuHeaders = setOf("recommended", "all contacts", "contacts", "call history", "keypad")
    private val actionOnly = Regex("""^[\[(][^\[\]()]+[\])]$""")
    private val counter = Regex("""^\d{1,3}\s+(.+)$""")
    private val dialogueNegation = Regex("""\b(?:no|not|never|cannot)\b|n['’]t\b""", RegexOption.IGNORE_CASE)

    fun source(text: String, origin: ClipOrigin): String? {
        val trimmed = text.trim().replace(spaces, " ")
        if (trimmed.none(Char::isLetter) || actionOnly.matches(trimmed)) return null
        if (origin == ClipOrigin.AUDIO) return trimmed
        var clean = buttonMarks.replace(trimmed, "").trim().trimEnd('|').trim()
        if (clean.endsWith(')') && clean.count { it == ')' } > clean.count { it == '(' }) clean = clean.dropLast(1).trim()
        if (clean.endsWith(']') && clean.count { it == ']' } > clean.count { it == '[' }) clean = clean.dropLast(1).trim()
        val key = TextMatch.normalize(clean)
        if (key.isEmpty() || key.split(' ').all { word -> word in controllerNames }) return null
        val header = counter.matchEntire(key)?.groupValues?.get(1)
        if (header in menuHeaders || (origin == ClipOrigin.SUBTITLE && key in menuHeaders)) return null
        if (clean.count(Char::isLetter) < 2) return null
        return clean
    }

    fun sameWords(a: String, b: String): Boolean {
        val left = TextMatch.normalize(a)
        val right = TextMatch.normalize(b)
        if (left == right) return left.isNotEmpty()
        if (dialogueNegation.containsMatchIn(a) != dialogueNegation.containsMatchIn(b)) return false
        if (TextMatch.endsQuestion(a) != TextMatch.endsQuestion(b)) return false
        val size = minOf(left.length, right.length)
        if (size < 14) return false
        if (left.contains(right) || right.contains(left)) return size * 5 >= maxOf(left.length, right.length) * 4
        val first = left.split(' ').toSet()
        val second = right.split(' ').toSet()
        return (first intersect second).size * 5 >= (first union second).size * 4
    }
}

internal object ClipTimeline {
    fun combine(speech: List<ClipText>, screen: List<ClipText>, exactKeys: Set<Long>): List<ClipText> {
        val visible = screen.filter { it.origin == ClipOrigin.SUBTITLE }
        val spoken = mutableListOf<ClipText>()
        for (cue in speech.sortedBy(ClipText::start)) {
            if (visible.any { coversSpeech(it, cue, exactKeys) }) continue
            val previous = spoken.lastOrNull()
            if (previous != null && cue.start < previous.end && ClipTextQuality.sameWords(previous.original, cue.original)) {
                spoken[spoken.lastIndex] = previous.copy(end = maxOf(previous.end, cue.end))
            } else {
                spoken += cue
            }
        }
        return (screen + spoken).sortedWith(compareBy({ it.start }, { priority(it.origin) }, { it.end }))
    }

    private fun coversSpeech(subtitle: ClipText, audio: ClipText, exactKeys: Set<Long>): Boolean {
        if (subtitle.start >= audio.end + 450 || audio.start >= subtitle.end + 450) return false
        if (ClipTextQuality.sameWords(subtitle.original, audio.original)) return true
        val overlap = minOf(subtitle.end, audio.end) - maxOf(subtitle.start, audio.start)
        // Readable text on screen takes precedence when it covers most of this utterance.
        val reliable = clipKey(subtitle.original) in exactKeys || subtitle.original.count(Char::isLetter) >= 12
        return reliable && overlap >= 300L && overlap * 5 >= (audio.end - audio.start) * 3
    }

    private fun priority(origin: ClipOrigin): Int = when (origin) {
        ClipOrigin.SUBTITLE -> 0
        ClipOrigin.AUDIO -> 1
        ClipOrigin.SCREEN -> 2
    }

    fun captionAt(cues: List<ClipText>, position: Long): ClipText? =
        cues.asSequence().filter { it.origin != ClipOrigin.SCREEN && position >= it.start && position < it.end }
            .minWithOrNull(compareBy({ priority(it.origin) }, { -it.start }))
}

internal fun clipKey(line: String): Long? = PackKey.key(line)?.let(PackKey::number)

internal object CaptureClipTranscript {
    private const val PACK = "capture-asr/gta-6-tr.gz"

    fun read(
        context: Context, capture: SavedCapture, options: ClipOptions, cancel: CancellationSignal,
        update: (ClipStage, Int) -> Unit,
    ): ClipTranscript {
        val screenShare = if (options.audio) 45 else 72
        val screen = attempt(cancel) {
            if (options.areas.isEmpty()) emptyList()
            else {
                update(ClipStage.OCR, 0)
                frames(context, capture.uri, options.areas, cancel) { update(ClipStage.OCR, it * screenShare / 100) }
            }
        }
        val audio = attempt(cancel) {
            if (!options.audio) emptyList()
            else {
                val start = if (options.areas.isEmpty()) 0 else screenShare
                update(ClipStage.AUDIO, start)
                CaptureClipAudio.transcribe(context, capture.uri, cancel) {
                    update(ClipStage.AUDIO, start + it * (72 - start) / 100)
                }.mapNotNull { cue -> ClipTextQuality.source(cue.original, cue.origin)?.let { cue.copy(original = it) } }
            }
        }
        if (audio.isFailure && screen.isFailure) throw IOException("Klip okunamadı.")
        cancel.throwIfCanceled()
        val candidates = audio.getOrDefault(emptyList()) + screen.getOrDefault(emptyList())
        if (candidates.isEmpty()) return ClipTranscript(emptyList(), audio.isFailure, screen.isFailure)
        update(ClipStage.TRANSLATING, 72)
        val keys = candidates.mapNotNull { clipKey(it.original) }.toSet()
        val bundled = runCatching { exactPack(context, keys, cancel) }.getOrDefault(emptyMap())
        cancel.throwIfCanceled()
        val installed = runCatching { ImportedGamePack.gtaTranslations(context, keys) }.getOrDefault(emptyMap())
        val known = bundled + installed
        val ordered = ClipTimeline.combine(audio.getOrDefault(emptyList()), screen.getOrDefault(emptyList()), known.keys)
        return ClipTranscript(translate(context, ordered, known, cancel, update), audio.isFailure, screen.isFailure)
    }

    private fun <T> attempt(cancel: CancellationSignal, work: () -> T): Result<T> =
        runCatching(work).also { cancel.throwIfCanceled() }

    private fun frames(
        context: Context, uri: Uri, areas: Map<ClipArea, FocusRegion>, cancel: CancellationSignal, progress: (Int) -> Unit,
    ): List<ClipText> = MediaMetadataRetriever().use { media ->
        media.setDataSource(context, uri)
        val duration = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ?.takeIf { it > 0 } ?: throw IOException("Klip süresi okunamadı.")
        val width = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.coerceAtLeast(1) ?: 1920
        val height = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.coerceAtLeast(1) ?: 1080
        val scaling = (1920f / maxOf(width, height)).coerceAtMost(1f)
        val hasScreenAreas = areas.keys.any { it.origin == ClipOrigin.SCREEN }
        val step = if (hasScreenAreas) maxOf(600L, (duration + 239) / 240)
            else maxOf(900L, (duration + 209) / 210)
        val cues = mutableListOf<ClipText>()
        var previous = emptyList<Int>()
        var position = 0L
        var framesRead = 0
        FocusOcr().use { reader ->
            while (position < duration) {
                cancel.throwIfCanceled()
                val sample = (position + step / 2).coerceAtMost(duration - 1)
                val frame = media.getScaledFrameAtTime(sample * 1_000, MediaMetadataRetriever.OPTION_CLOSEST,
                    (width * scaling).toInt().coerceAtLeast(1), (height * scaling).toInt().coerceAtLeast(1))
                val found = if (frame == null) emptyList() else try {
                    framesRead++
                    areas.entries.flatMap { (area, region) ->
                        cancel.throwIfCanceled()
                        val items = Tasks.await(reader.read(frame, region), 15, TimeUnit.SECONDS)
                        items.mapNotNull { line ->
                            val text = ClipTextQuality.source(line.source, area.origin) ?: return@mapNotNull null
                            val anchor = ClipAnchor.sample(line, frame.width, frame.height, sample)
                            ClipText(position, minOf(duration, position + step), text, area.origin,
                                anchors = listOfNotNull(anchor))
                        }
                    }
                } finally {
                    frame.recycle()
                }
                previous = addFrame(cues, previous, found)
                position += step
                progress((minOf(position, duration) * 100 / duration).toInt())
            }
        }
        if (framesRead == 0) throw IOException("Klipten görüntü alınamadı.")
        cues
    }

    internal fun addFrame(cues: MutableList<ClipText>, previous: List<Int>, found: List<ClipText>): List<Int> {
        val current = mutableListOf<Int>()
        for (cue in found.sortedBy { if (it.origin == ClipOrigin.SUBTITLE) 0 else 1 }) {
            if (current.any { sameObservation(cues[it], cue) }) continue
            val old = previous.firstOrNull {
                it !in current && cues[it].origin == cue.origin && sameObservation(cues[it], cue)
            }
            if (old == null) {
                current += cues.size
                cues += cue
            } else {
                current += old
                val before = cues[old]
                // An exact repeat extends the visible phrase. Keep the fuller OCR observation after a small variation.
                val reading = if (cue.original.length > before.original.length) cue.original else before.original
                cues[old] = before.copy(end = cue.end, original = reading, anchors = before.anchors + cue.anchors)
            }
        }
        return current
    }

    private fun sameObservation(before: ClipText, next: ClipText): Boolean {
        if (!ClipTextQuality.sameWords(before.original, next.original)) return false
        val first = before.anchors.lastOrNull()?.box ?: return true
        val second = next.anchors.firstOrNull()?.box ?: return true
        return first.near(second)
    }

    private fun translate(
        context: Context, cues: List<ClipText>, known: Map<Long, String>, cancel: CancellationSignal,
        progress: (ClipStage, Int) -> Unit,
    ): List<ClipText> {
        val engine = GameTranslatorEngine(context)
        try {
            val imageReplies = mutableMapOf<String, String?>()
            var previous: ClipText? = null
            return cues.mapIndexed { step, cue ->
                cancel.throwIfCanceled()
                val original = cue.original
                val preceding = previous?.takeIf { cue.start - it.end in -1_000..8_000 }?.original
                val translated = known[clipKey(original)]?.takeIf {
                    TextMatch.endsQuestion(it) == TextMatch.endsQuestion(original)
                } ?: if (cue.origin == ClipOrigin.AUDIO) {
                    await(engine, TranslationInput(original, ReadingArea.SUBTITLES, preceding), cancel)
                } else imageReplies.getOrPut(original) {
                    // The same game text path used for still-image translation.
                    await(engine, TranslationInput(original, ReadingArea.GAME_TEXT), cancel)
                }
                if (cue.origin != ClipOrigin.SCREEN) previous = cue
                progress(ClipStage.TRANSLATING, 72 + (step + 1) * 28 / cues.size)
                cue.copy(turkish = translated?.trim()?.takeIf {
                    it.isNotEmpty() && TextMatch.normalize(it) != TextMatch.normalize(original)
                })
            }
        } finally {
            engine.close()
        }
    }

    private fun await(engine: GameTranslatorEngine, input: TranslationInput, cancel: CancellationSignal): String? {
        val latch = CountDownLatch(1)
        var text: String? = null
        engine.translate(input) { result ->
            text = result.text
            latch.countDown()
        }
        repeat(100) {
            cancel.throwIfCanceled()
            if (latch.await(300, TimeUnit.MILLISECONDS)) return text
        }
        return null
    }

    private fun exactPack(context: Context, keys: Set<Long>, cancel: CancellationSignal): Map<Long, String> {
        if (keys.isEmpty()) return emptyMap()
        val entries = mutableMapOf<Long, String>()
        val segments = mutableMapOf<Long, String>()
        val stream = context.assets.open(PACK)
        GZIPInputStream(stream, 64 * 1024).bufferedReader(Charsets.UTF_8).use { reader ->
            JsonReader(reader).use { json ->
                json.beginObject()
                while (json.hasNext()) {
                    val target = when (json.nextName()) {
                        "entries" -> entries
                        "segments" -> segments
                        else -> null
                    }
                    if (target == null || json.peek() != JsonToken.BEGIN_OBJECT) {
                        json.skipValue()
                        continue
                    }
                    json.beginObject()
                    while (json.hasNext()) {
                        cancel.throwIfCanceled()
                        val key = PackKey.number(json.nextName())
                        if (key != null && key in keys && json.peek() == JsonToken.STRING) {
                            GamePack.cleaned(json.nextString()).takeIf(String::isNotBlank)?.let { target[key] = it }
                        } else json.skipValue()
                    }
                    json.endObject()
                }
                json.endObject()
            }
        }
        return segments + entries
    }
}
