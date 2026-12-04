// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.util.Log
import com.draborneagle.draborntranslate.Gta6Profile
import com.draborneagle.draborntranslate.camera.CameraSceneArchive
import com.draborneagle.draborntranslate.camera.CameraSceneIdentity
import com.draborneagle.draborntranslate.camera.CameraSceneIndex
import com.draborneagle.draborntranslate.camera.CameraScenePosition
import com.gametranslator.gametranslator_mobile.core.PackKey
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

internal class MissionSpeechIndex(
    private val scenes: CameraSceneIndex,
    fingerprints: Map<Long, IntArray>,
) {
    private val canonical = fingerprints.entries.groupBy({ withoutFillers(it.value) }, { it.key })

    val isEmpty get() = scenes.isEmpty

    internal data class Candidates(
        val positions: List<CameraScenePosition>,
        val occursElsewhere: Boolean,
        val distinct: Boolean,
    )

    fun candidates(english: String): Candidates {
        val spoken = LiveLanguage.matchingKey(english)
        val words = withoutFillers(LiveLanguage.tokenKeys(spoken))
        val keys = setOfNotNull(PackKey.keyNumber(english), PackKey.keyNumber(LiveLanguage.spokenSpelling(english))) +
            canonical[words].orEmpty()
        return Candidates(
            scenes.positions(keys),
            scenes.occursOutsideScenes(keys),
            spoken.length >= 24 && words.distinct().size >= 5,
        )
    }

    companion object {
        private val fillers = LiveLanguage.tokenKeys("uh um erm uhm").toSet()
        private fun withoutFillers(words: IntArray) = words.filterNot(fillers::contains)

        private var shared: MissionSpeechIndex? = null

        @Synchronized
        fun load(context: Context): MissionSpeechIndex {
            shared?.let { return it }
            val scenes = CameraSceneArchive.forLiveAudio(context)
            val words = runCatching {
                DataInputStream(GZIPInputStream(context.assets.open("live-audio/gta-spoken-index.bin.gz"))
                    .buffered()).use { input ->
                    val count = input.readInt()
                    require(count in 1..150_000)
                    buildMap(count) {
                        repeat(count) {
                            val hash = input.readLong()
                            val length = input.readUnsignedByte()
                            require(length in 1..70)
                            put(hash, IntArray(length) { input.readInt() })
                        }
                    }
                }
            }.onFailure { Log.w("LiveAudio", "GTA 6 konuşma dizini açılamadı", it) }.getOrDefault(emptyMap())
            return MissionSpeechIndex(scenes, words).also { if (!it.isEmpty) shared = it }
        }
    }
}

/** Only confirmed speech advances this tracker. It never plays lines the microphone has not heard. */
internal class MissionSpeech(private val index: MissionSpeechIndex) {
    data class Match(val identity: CameraSceneIdentity, val turkish: String?)
    private data class Clue(val words: String, val at: Long, val candidates: MissionSpeechIndex.Candidates)

    private var clue: Clue? = null
    private var confirmed: CameraScenePosition? = null
    private var confirmedAt = 0L

    fun active(at: Long): CameraSceneIdentity? =
        confirmed?.scene?.identity?.takeIf { at - confirmedAt in 0..CONTEXT_MS }

    fun observe(english: String, at: Long): Match? {
        val current = index.candidates(english)
        val normal = LiveLanguage.matchingKey(english)
        val before = clue
        if (current.positions.isNotEmpty()) clue = Clue(normal, at, current)
        val distinctMatch = current.positions.singleOrNull()?.takeIf { current.distinct && !current.occursElsewhere }
        val sequence = before?.takeIf { at - it.at in 1..MATCH_MS && it.words != normal &&
            (it.candidates.distinct || current.distinct) }?.let { earlier ->
            current.positions.singleOrNull { now ->
                earlier.candidates.positions.any { prior ->
                    now.scene === prior.scene && now.ordinal - prior.ordinal in 1..4
                }
            }
        }
        val nearby = confirmed?.takeIf { active(at) != null && !current.occursElsewhere &&
            normal.count { it == ' ' } >= 2 }?.let { prior ->
            current.positions.singleOrNull { now ->
                now.scene === prior.scene && now.ordinal - prior.ordinal in 0..4
            }
        }
        val chosen = distinctMatch ?: sequence ?: nearby ?: return null
        confirmed = chosen
        confirmedAt = at
        val line = chosen.cue.line.caption.turkish
        val body = Gta6Profile.speakerName(line)?.let { line.substring(it.length + 1).trim() } ?: line
        val translation = line.takeIf { LiveMeaning(english, preserveNames = false).accepts(body) }
        return Match(chosen.scene.identity, translation)
    }

    private companion object {
        const val MATCH_MS = 10_000L
        const val CONTEXT_MS = 30_000L
    }
}
