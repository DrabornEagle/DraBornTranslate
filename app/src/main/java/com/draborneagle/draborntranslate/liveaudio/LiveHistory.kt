// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.Writer
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal class LiveHistory(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "live-audio-history.db", null, 1,
) {
    data class Entry(val id: Long, val cue: LiveCaption)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE captions (id INTEGER PRIMARY KEY, english TEXT NOT NULL, turkish TEXT NOT NULL,
            speaker TEXT, portrait TEXT, mission TEXT, mission_en TEXT, scene TEXT, archived INTEGER NOT NULL,
            wall INTEGER NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, session INTEGER NOT NULL)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun save(cue: LiveCaption) {
        writableDatabase.insertOrThrow("captions", null, ContentValues().apply {
            put("english", cue.english); put("turkish", cue.turkish); put("speaker", cue.speaker)
            put("portrait", cue.portrait); put("mission", cue.mission); put("mission_en", cue.missionEnglish)
            put("scene", cue.scene); put("archived", if (cue.archived) 1 else 0); put("wall", cue.wallTime)
            put("start", cue.startMs); put("end", cue.endMs); put("session", cue.sessionStarted)
        })
    }

    fun recent(search: String, offset: Int, pageSize: Int = 75): List<Entry> {
        val pattern = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val where = if (search.isBlank()) null else
            "english LIKE ? ESCAPE '\\' OR turkish LIKE ? ESCAPE '\\' OR speaker LIKE ? ESCAPE '\\' OR mission LIKE ? ESCAPE '\\' OR mission_en LIKE ? ESCAPE '\\'"
        return readableDatabase.query("captions", null, where,
            if (where == null) null else Array(5) { pattern }, null, null, "id DESC", "$pageSize OFFSET $offset").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Entry(cursor.getLong(0), cursor.caption()))
            }
        }
    }

    private fun android.database.Cursor.caption() = LiveCaption(
        english = getString(1), turkish = getString(2), speaker = nullable(3), portrait = nullable(4),
        mission = nullable(5), missionEnglish = nullable(6), scene = nullable(7), archived = getInt(8) != 0,
        wallTime = getLong(9), startMs = getLong(10), endMs = getLong(11), sessionStarted = getLong(12),
    )

    private fun android.database.Cursor.nullable(index: Int) = if (isNull(index)) null else getString(index)

    fun delete(id: Long) { writableDatabase.delete("captions", "id=?", arrayOf(id.toString())) }
    fun clear() { writableDatabase.delete("captions", null, null) }

    fun write(output: Writer, srt: Boolean) {
        val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, Locale.forLanguageTag("tr-TR"))
        var index = 0
        var reference = 0L
        var sessionId = Long.MIN_VALUE
        var sessionOffset = 0L
        var lastEnd = 0L
        readableDatabase.query("captions", null, null, null, null, null, "id ASC").use { cursor ->
            while (cursor.moveToNext()) {
                val cue = cursor.caption()
                val speaker = cue.speaker?.plus(": ").orEmpty()
                if (srt) {
                    if (sessionId != cue.sessionStarted) {
                        sessionId = cue.sessionStarted
                        reference = cue.startMs
                        sessionOffset = if (index == 0) 0L else lastEnd + 500
                    }
                    val start = (sessionOffset + cue.startMs - reference).coerceAtLeast(lastEnd)
                    val end = maxOf(start + 240, sessionOffset + cue.endMs - reference)
                    lastEnd = end
                    output.write((++index).toString() + "\n" + timestamp(start) + " --> " + timestamp(end) + "\n" +
                        speaker + cue.turkish + "\n\n")
                } else {
                    val meta = listOfNotNull(format.format(Date(cue.wallTime)), cue.mission, cue.missionEnglish, cue.scene,
                        if (cue.archived) "GTA 6 arşivi" else "Canlı çeviri")
                    output.write(meta.joinToString(" · ") + "\n" + speaker + cue.turkish + "\n" + cue.english + "\n\n")
                }
            }
        }
    }

    private fun timestamp(ms: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d",
        ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
}
