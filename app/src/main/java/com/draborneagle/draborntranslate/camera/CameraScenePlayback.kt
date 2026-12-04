// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import com.draborneagle.draborntranslate.Gta6Profile
import com.gametranslator.gametranslator_mobile.core.PackKey
import kotlin.math.abs

internal data class CameraSceneLine(
    val key: Long?,
    val caption: CameraCaption,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val speaker: String? = null,
)

internal data class CameraSceneCue(val line: CameraSceneLine, val startMs: Long, val endMs: Long)

internal data class CameraSceneIdentity(
    val missionId: String,
    val sceneId: String,
    val missionName: String,
    val sceneName: String,
    val cinematic: Boolean,
)

internal class CameraScene private constructor(
    val identity: CameraSceneIdentity,
    val cues: List<CameraSceneCue>,
    val estimated: Boolean,
) {
    val boundaries = cues.flatMap { listOf(it.startMs, it.endMs) }.distinct().sorted()

    fun canPlay(allowEstimate: Boolean) = !estimated || allowEstimate && identity.cinematic &&
        cues.all { it.line.caption.turkish.isNotBlank() }

    companion object {
        private const val MAX_TIME_MS = 30 * 60 * 1000L
        private const val ESTIMATED_GAP_MS = 140L

        fun from(identity: CameraSceneIdentity, lines: List<CameraSceneLine>): CameraScene {
            require(lines.isNotEmpty())
            val measured = lines.size >= 2 && lines.all { it.startMs != null && it.endMs != null &&
                it.caption.turkish.isNotBlank() &&
                it.startMs in 0 until MAX_TIME_MS && it.endMs in (it.startMs + 1)..MAX_TIME_MS } &&
                lines.zipWithNext().all { (earlier, later) -> earlier.startMs!! <= later.startMs!! }
            var elapsed = 0L
            val cues = lines.map { line ->
                val start = if (measured) line.startMs!! else elapsed
                val end = if (measured) line.endMs!! else start + readingTime(line.caption.turkish)
                elapsed = end + ESTIMATED_GAP_MS
                CameraSceneCue(line, start, end)
            }
            return CameraScene(identity, cues, estimated = !measured)
        }

        private fun readingTime(text: String): Long {
            val body = subtitleBody(text)
            val letters = body.count(Char::isLetterOrDigit)
            val words = PackKey.canon(body).count { it == ' ' } + 1
            return maxOf(660L + words * 260L, 500L + letters * 49L).coerceIn(1050L, 6900L)
        }
    }
}

internal data class CameraScenePosition(val scene: CameraScene, val ordinal: Int) {
    val cue get() = scene.cues[ordinal]
    val canContinue get() = ordinal < scene.cues.lastIndex
}

internal class CameraSceneIndex(
    val scenes: List<CameraScene>,
    private val unplacedKeys: Set<Long> = emptySet(),
) {
    private val byKey = scenes.flatMap { scene ->
        scene.cues.flatMapIndexed { index, cue ->
            val position = CameraScenePosition(scene, index)
            setOfNotNull(cue.line.key, PackKey.keyNumber(subtitleBody(cue.line.caption.english))).map { it to position }
        }
    }.groupBy({ it.first }, { it.second })
    val isEmpty get() = byKey.isEmpty()

    fun positions(keys: Set<Long>) = keys.flatMap { byKey[it].orEmpty() }.distinct()
    fun occursOutsideScenes(keys: Set<Long>) = keys.any(unplacedKeys::contains)
}

internal data class CameraSceneFrame(val scene: CameraScene, val caption: CameraCaption?, val nextAt: Long)

/** Follows one recognized cutscene, using the camera only to identify it and correct the clock. */
internal class CameraScenePlayback(
    private val index: CameraSceneIndex,
    private val allowEstimate: Boolean,
) {
    private data class Reading(
        val normal: String,
        val raw: String,
        val keys: Set<Long>,
        val firstAt: Long,
        var latestAt: Long,
        var confirmed: Boolean = false,
    ) {
        val distinctive get() = normal.length >= 20 && normal.split(' ').distinct().size >= 4
    }

    private data class Match(val reading: Reading, val positions: List<CameraScenePosition>)

    private data class Playing(
        val position: CameraScenePosition,
        var startedAt: Long,
        val english: String,
        var lastSeenAt: Long,
    )

    private var candidate: Reading? = null
    private var previous: Match? = null
    private var playing: Playing? = null
    private var suppressed: CameraScene? = null
    private var recognized: CameraScene? = null
    private var recognizedAt = 0L

    fun sceneAt(now: Long): CameraScene? = recognized?.takeIf { now - recognizedAt < MATCH_WINDOW_MS }

    fun observe(text: String?, observedAt: Long): Boolean {
        if (text.isNullOrBlank()) {
            candidate = null
            return false
        }
        val normal = PackKey.canon(subtitleBody(text))
        if (normal.isEmpty()) {
            candidate = null
            return false
        }

        val existing = candidate
        val reading = if (existing != null && existing.normal == normal &&
            observedAt - existing.latestAt in 0..MAX_OCR_GAP_MS) {
            existing.apply { latestAt = observedAt }
        } else {
            candidate = Reading(normal, text, setOfNotNull(PackKey.canonNumber(normal), PackKey.keyNumber(text)),
                observedAt, observedAt)
            return false
        }
        val active = playing
        if (reading.confirmed) {
            if (active != null && active.position in index.positions(reading.keys)) {
                active.lastSeenAt = observedAt
                recognizedAt = observedAt
            }
            return false
        }
        reading.confirmed = true
        val positions = index.positions(reading.keys)
        if (active != null) {
            val sameScene = positions.filter { it.scene === active.position.scene }
            if (active.position in sameScene) {
                active.lastSeenAt = observedAt
                recognizedAt = observedAt
                return false
            }
            val forward = sameScene.filter { it.ordinal > active.position.ordinal }
                .minByOrNull { abs(it.cue.startMs - (observedAt - active.startedAt)) }
            if (forward != null) {
                start(forward, reading)
                return true
            }
            // Ignore slightly older reads. OCR can still see the previous line as a subtitle changes.
            if (sameScene.isNotEmpty()) return false
        }

        val prior = previous
        previous = Match(reading, positions)
        val unshared = !index.occursOutsideScenes(reading.keys)
        val strong = positions.singleOrNull()?.takeIf { reading.distinctive && unshared }
        val sequence = prior?.takeIf {
            it.reading.normal != reading.normal && reading.firstAt - it.reading.firstAt in 1..MATCH_WINDOW_MS &&
                (reading.distinctive || it.reading.distinctive)
        }?.let { before ->
            positions.singleOrNull { current ->
                before.positions.any { it.scene === current.scene && current.ordinal - it.ordinal in 1..3 }
            }
        }
        val match = sequence ?: strong
        if (match != null) {
            if (match.scene !== suppressed && match.canContinue && match.scene.canPlay(allowEstimate)) {
                start(match, reading)
                return true
            }
            val changed = active != null || recognized !== match.scene
            if (active != null) stop()
            recognized = match.scene
            recognizedAt = reading.latestAt
            return changed
        }
        if (active != null && reading.distinctive && !unshared) {
            stop()
            return true
        }
        return false
    }

    fun frame(now: Long): CameraSceneFrame? {
        val active = playing ?: return null
        val scene = active.position.scene
        val anchor = active.position.cue
        var elapsed = now - active.startedAt
        if (elapsed >= anchor.endMs && now - active.lastSeenAt < VISIBLE_HOLD_MS) {
            // The game still displays the confirmed line. Hold it before advancing the estimate.
            active.startedAt += elapsed - anchor.endMs
            return CameraSceneFrame(scene, CameraCaption(anchor.line.caption.turkish, active.english),
                active.lastSeenAt + VISIBLE_HOLD_MS)
        }
        if (elapsed >= scene.boundaries.last()) {
            stop()
            return null
        }
        elapsed = elapsed.coerceAtLeast(anchor.startMs)
        val visible = scene.cues.filter { elapsed >= it.startMs && elapsed < it.endMs }
        val captions = visible.mapNotNull { cue ->
            val line = cue.line.caption
            if (line.turkish.isBlank()) null
            else if (cue === anchor && line.english.isEmpty()) line.copy(english = active.english)
            else line
        }.distinct()
        val caption = if (captions.isEmpty()) null else CameraCaption(
            captions.joinToString("\n", transform = CameraCaption::turkish),
            captions.map(CameraCaption::english).filter(String::isNotBlank).joinToString("\n"),
        )
        val found = scene.boundaries.binarySearch(elapsed)
        val next = scene.boundaries[if (found >= 0) found + 1 else -found - 1]
        return CameraSceneFrame(scene, caption, active.startedAt + next)
    }

    fun stop(suppressCurrent: Boolean = true) {
        if (suppressCurrent) playing?.let { suppressed = it.position.scene }
        else suppressed = null
        playing = null
        recognized = null
        candidate = null
        previous = null
    }

    private fun start(position: CameraScenePosition, reading: Reading) {
        suppressed = null
        previous = null
        recognized = position.scene
        recognizedAt = reading.latestAt
        playing = Playing(position, reading.firstAt - position.cue.startMs, reading.raw, reading.latestAt)
    }

    private companion object {
        const val MAX_OCR_GAP_MS = 900L
        const val MATCH_WINDOW_MS = 7500L
        const val VISIBLE_HOLD_MS = 550L
    }
}

private fun subtitleBody(text: String): String {
    val speaker = Gta6Profile.speakerName(text) ?: return text
    return text.substring(speaker.length + 1)
}
