// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.AtomicFile
import android.util.JsonReader
import android.util.JsonToken
import com.draborneagle.draborntranslate.GtaMission
import com.draborneagle.draborntranslate.GtaMissionCatalog
import com.draborneagle.draborntranslate.GtaMissionSearchLanguage
import com.draborneagle.draborntranslate.GtaMissionRecording
import com.draborneagle.draborntranslate.GtaMissionStore
import com.draborneagle.draborntranslate.GtaTextType
import com.draborneagle.draborntranslate.ImportedGamePack
import com.gametranslator.gametranslator_mobile.core.GamePack
import com.gametranslator.gametranslator_mobile.core.PackKey
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.json.JSONObject

internal data class ArchiveHit(
    val turkish: String?,
    val speaker: String? = null,
    val portrait: String? = null,
    val mission: String? = null,
    val missionEnglish: String? = null,
    val scene: String? = null,
)

internal class LiveArchive(private val context: Context) : AutoCloseable {
    @Volatile private var missionIndex: MissionIndex? = null
    private var exact: SQLiteDatabase? = null
    private val dbLock = Any()
    private val portraits by lazy {
        runCatching { context.assets.open("character-portraits.json").bufferedReader().use {
            JSONObject(it.readText()).optJSONObject("names")
        } }.getOrNull()
    }
    private var closed = false
    private var established: String? = null
    private var candidate: String? = null
    private var candidateWhen = 0L
    private var lastClue = ""
    private var hits = 0
    private var activeWhen = 0L
    private var lastOrdinal = -1
    private var lastScene: String? = null

    fun prepare(cancelled: () -> Boolean) {
        val catalog = runCatching { GtaMissionStore.catalog(context) }.getOrNull()
        if (catalog != null && !cancelled()) missionIndex = MissionIndex(context, catalog, cancelled)
        if (cancelled()) return
        val installedName = ImportedGamePack.sourceFiles(context).firstOrNull { it.first.startsWith("gta-6") }?.first
        val installed = installedName?.let { File(context.filesDir, it) }?.takeIf(File::isFile)
        val fingerprint = installed?.let { it.name + "-" + it.lastModified() + "-" + it.length() } ?: "offline"
        val folder = File(context.noBackupFilesDir, "live-archive").apply { mkdirs() }
        val verified = File(folder, "v1-" + fingerprint + ".db")
        synchronized(buildLock) {
            if (cancelled()) return
            if (!verified.isFile) buildExactIndex(verified, installed, cancelled)
            if (verified.isFile && !cancelled()) {
                val opened = SQLiteDatabase.openDatabase(verified.absolutePath, null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                synchronized(dbLock) {
                    if (closed) opened.close() else {
                        exact?.close()
                        exact = opened
                    }
                }
                folder.listFiles()?.filter { it.extension == "db" && it != verified }?.forEach(File::delete)
            }
        }
    }

    fun query(heard: String, options: LiveOptions, reliable: Boolean): ArchiveHit? {
        val index = missionIndex
        val normalized = LiveLanguage.matchingKey(heard)
        val count = normalized.split(' ').count(String::isNotBlank)
        val manual = options.manualMission
        val automatic = options.automaticMission
        val now = SystemClock.elapsedRealtime()
        if (established != null && now - activeWhen > 90_000) {
            established = null
            lastOrdinal = -1
            lastScene = null
        }
        val priority = manual ?: established?.takeIf { automatic }
        val spokenKeys = listOfNotNull(PackKey.keyNumber(heard), PackKey.keyNumber(LiveLanguage.spokenSpelling(heard))).distinct()
        val matched = index?.lookup(normalized, spokenKeys, priority,
            if (priority == established) lastScene else null, if (priority == established) lastOrdinal else -1)
        if (automatic && manual == null && matched != null && count >= 4 && reliable && matched.similarity >= .93) {
            remember(matched.line, normalized, now)
        }
        val row = matched?.line
        val verifiedMission = row?.takeIf {
            reliable && count >= 4 && matched.similarity >= .93 &&
                (manual == it.mission.id || automatic && established == it.mission.id)
        }
        if (verifiedMission != null) {
            lastOrdinal = verifiedMission.sequence
            lastScene = verifiedMission.scene
            activeWhen = now
        }
        val translated = row?.turkish?.takeIf { reliable && matched.similarity >= .92 }
            ?: row?.sourceKey?.takeIf { reliable && matched.similarity >= .93 }?.let(::translated)
            ?: spokenKeys.firstNotNullOfOrNull { key -> if (count >= 3 && reliable) translated(key) else null }
        if (translated == null && verifiedMission == null) return null
        val speaker = verifiedMission?.speaker?.takeIf { verifiedMission.scene != null }
        return ArchiveHit(
            turkish = translated,
            speaker = speaker,
            portrait = speaker?.let(::portrait),
            mission = verifiedMission?.mission?.nameIn(GtaMissionSearchLanguage.TURKISH),
            missionEnglish = verifiedMission?.mission?.alternateNameIn(GtaMissionSearchLanguage.TURKISH),
            scene = verifiedMission?.scene,
        )
    }

    private fun remember(line: IndexedLine, key: String, now: Long) {
        val mission = line.mission.id
        if (candidate != mission || now - candidateWhen >= 50_000) {
            candidate = mission
            hits = 0
            lastClue = ""
        }
        if (key != lastClue) {
            hits++
            lastClue = key
        }
        candidateWhen = now
        if (hits >= 2 && established != mission) {
            established = mission
            lastOrdinal = -1
            lastScene = null
            activeWhen = now
        }
    }

    private fun translated(key: Long): String? = synchronized(dbLock) {
        exact?.rawQuery("SELECT tr FROM translation WHERE id=?", arrayOf(key.toString()))?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }

    private fun buildExactIndex(target: File, installed: File?, cancelled: () -> Boolean) {
        val working = File.createTempFile("live-archive-", ".part", target.parentFile)
        try {
            SQLiteDatabase.openOrCreateDatabase(working, null).use { db ->
                db.execSQL("PRAGMA journal_mode=DELETE")
                db.execSQL("CREATE TABLE translation (id INTEGER PRIMARY KEY, tr TEXT NOT NULL)")
                db.beginTransaction()
                try {
                    context.assets.open("capture-asr/gta-6-tr.gz").use { addPack(db, it, cancelled) }
                    if (installed != null && !cancelled()) {
                        AtomicFile(installed).openRead().use { addPack(db, it, cancelled) }
                    }
                    if (!cancelled()) db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (!cancelled() && !working.renameTo(target)) error("GTA 6 replik indeksi kaydedilemedi.")
        } finally {
            working.delete()
        }
    }

    private fun addPack(db: SQLiteDatabase, source: InputStream, cancelled: () -> Boolean) {
        val bytes = source.buffered(64 * 1024)
        bytes.mark(2)
        val gzip = bytes.read() == 0x1f && bytes.read() == 0x8b
        bytes.reset()
        val plain = if (gzip) GZIPInputStream(bytes, 64 * 1024) else bytes
        val replace = db.compileStatement("INSERT OR REPLACE INTO translation VALUES (?,?)")
        val insert = db.compileStatement("INSERT OR IGNORE INTO translation VALUES (?,?)")
        try {
            JsonReader(plain.bufferedReader()).use { json ->
                json.beginObject()
                while (json.hasNext() && !cancelled()) {
                    val field = json.nextName()
                    if (field !in setOf("entries", "segments") || json.peek() != JsonToken.BEGIN_OBJECT) {
                        json.skipValue()
                        continue
                    }
                    val statement = if (field == "entries") replace else insert
                    json.beginObject()
                    while (json.hasNext() && !cancelled()) {
                        val key = PackKey.number(json.nextName())
                        if (key == null || json.peek() != JsonToken.STRING) {
                            json.skipValue()
                            continue
                        }
                        val tr = GamePack.cleaned(json.nextString())
                        if (tr.isEmpty()) continue
                        statement.bindLong(1, key)
                        statement.bindString(2, tr)
                        statement.executeInsert()
                    }
                    if (!cancelled()) json.endObject()
                }
                if (!cancelled()) json.endObject()
            }
        } finally {
            replace.close()
            insert.close()
        }
    }

    override fun close() = synchronized(dbLock) {
        closed = true
        exact?.close()
        exact = null
    }

    private fun portrait(speaker: String): String? {
        val name = LiveLanguage.key(speaker).replace(" ", "")
        val primary = when (name) {
            "lucia" -> "luciacaminos"
            "jason" -> "jasonduval"
            "raul" -> "raulbautista"
            "drequan" -> "drequanpriest"
            else -> name
        }
        val file = portraits?.optString(primary).orEmpty()
        return "gta-character-portraits/$file".takeIf { file.matches(Regex("[a-f0-9]{24}[.]webp")) }
    }

    companion object { private val buildLock = Any() }

}

private data class IndexedLine(
    val mission: GtaMission,
    val turkish: String?,
    val sourceKey: Long?,
    val speaker: String?,
    val scene: String?,
    val sequence: Int,
    val words: IntArray?,
)

private data class ScoredLine(val line: IndexedLine, val similarity: Double, val rank: Double)

private class MissionIndex(context: Context, val catalog: GtaMissionCatalog, cancelled: () -> Boolean) {
    private val rows: List<IndexedLine> = buildRows(context, cancelled)
    private val exact = rows.filter { it.sourceKey != null }.groupBy { it.sourceKey }
    private val inverted = buildMap<Int, MutableList<Int>> {
        rows.forEachIndexed { index, row ->
            row.words?.distinct()?.filterNot(ignoredWords::contains)?.forEach {
                getOrPut(it) { mutableListOf() }.add(index)
            }
        }
    }

    private fun buildRows(context: Context, cancelled: () -> Boolean): List<IndexedLine> {
        val fingerprints = readFingerprints(context, cancelled)
        return buildList {
            for (mission in catalog.missions) {
                if (cancelled()) break
                val dialogue = runCatching { GtaMissionStore.dialogue(context, mission.id) }.getOrNull()
                    ?: runCatching { GtaMissionRecording.dialogue(context, mission.id) }.getOrNull()
                val lines = dialogue?.inReadingOrder() ?: runCatching { GtaMissionStore.texts(context, catalog, mission) }
                    .getOrDefault(emptyList())
                val scenes = (dialogue?.scenes ?: mission.scenes).associateBy { it.id }
                val identity = catalog.mission(mission.id) ?: mission
                lines.filter { it.type == GtaTextType.DIALOGUE }.forEachIndexed { i, line ->
                    val key = line.subtitleKey ?: line.english?.let(PackKey::keyNumber)
                    val words = key?.let(fingerprints::get) ?: line.english?.let { LiveLanguage.tokenKeys(LiveLanguage.matchingKey(it)) }
                    if (key == null && words == null) return@forEachIndexed
                    val speaker = line.speaker?.trim()?.takeUnless {
                        it.isEmpty() || it.equals("NPC", true) || it.contains("belirsiz", true) ||
                            it.contains("unknown", true) || it.contains(" / ")
                    }
                    add(IndexedLine(identity, line.turkish?.takeIf(String::isNotBlank),
                        key, speaker, line.sceneId?.let(scenes::get)?.title, i, words))
                }
            }
        }
    }

    fun lookup(normal: String, keys: List<Long>, mission: String?, scene: String?, lastOrdinal: Int): ScoredLine? {
        val direct = keys.flatMap { exact[it].orEmpty() }
        val words = LiveLanguage.tokenKeys(normal)
        if (direct.isEmpty() && words.size < 5) return null
        val queryTerms = words.toSet()
        val choices = if (direct.isNotEmpty()) direct else queryTerms.asSequence().mapNotNull(inverted::get)
            .filter { it.size <= 1200 }.sortedBy(List<Int>::size).take(5)
            .flatten().distinct().take(400).map(rows::get).toList()
        val negation = protectedWords.any(queryTerms::contains)
        val hits = choices.mapNotNull { row ->
            val candidate = row.words
            val clean = if (row.sourceKey != null && row.sourceKey in keys) 1.0 else {
                if (candidate == null || candidate.size < 5 || protectedWords.any(candidate::contains) != negation) return@mapNotNull null
                LiveLanguage.similarity(words, candidate)
            }
            val inContext = row.mission.id == mission
            if (clean < if (inContext) .92 else .96) return@mapNotNull null
            val ahead = inContext && lastOrdinal >= 0 && row.sequence in (lastOrdinal + 1)..(lastOrdinal + 6)
            ScoredLine(row, clean, clean + (if (inContext) .066 else 0.0) +
                (if (inContext && scene != null && row.scene == scene) .028 else 0.0) + (if (ahead) .016 else 0.0))
        }.sortedByDescending(ScoredLine::rank)
        val top = hits.firstOrNull() ?: return null
        val alternative = hits.drop(1).firstOrNull { other ->
            other.line.mission.id != top.line.mission.id || other.line.speaker != top.line.speaker ||
                other.line.turkish != top.line.turkish || other.line.scene != top.line.scene
        }
        if (alternative != null && top.rank - alternative.rank < if (top.similarity == 1.0) .059 else .095) return null
        return top
    }

    private fun readFingerprints(context: Context, cancelled: () -> Boolean): Map<Long, IntArray> = runCatching {
        val words = HashMap<Long, IntArray>()
        DataInputStream(BufferedInputStream(GZIPInputStream(context.assets.open("live-audio/gta-spoken-index.bin.gz")))).use {
            val count = it.readInt()
            require(count in 1..150_000)
            repeat(count) { _ ->
                if (cancelled()) return emptyMap()
                val key = it.readLong()
                val tokens = it.readUnsignedByte()
                if (tokens !in 1..70) throw EOFException("Geçersiz replik dizini.")
                words[key] = IntArray(tokens) { _ -> it.readInt() }
            }
        }
        words
    }.getOrDefault(emptyMap())

    companion object {
        private val ignoredWords = LiveLanguage.tokenKeys("the and you that was for not with from have this get are but your all").toSet()
        private val protectedWords = LiveLanguage.tokenKeys("not never no nothing nobody neither").toSet()
    }
}
