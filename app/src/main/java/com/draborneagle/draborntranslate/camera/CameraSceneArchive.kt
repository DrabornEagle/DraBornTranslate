// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.content.Context
import android.net.Uri
import android.util.Log
import com.draborneagle.draborntranslate.Gta6Profile
import com.draborneagle.draborntranslate.GtaMissionPack
import com.draborneagle.draborntranslate.ImportedGamePack
import com.draborneagle.draborntranslate.copyLimited
import com.gametranslator.gametranslator_mobile.core.PackKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.zip.ZipFile

/** Uses the Görev Ara/Oku conversations and an optional archive with scene-relative timecodes. */
internal object CameraSceneArchive {
    private const val ASSET_PREFIX = "gta-6-personal-conversations-"
    private const val LOCAL_ARCHIVE = "gta-6-camera-timings.zip"

    private data class Archive(val scenes: List<CameraScene>, val unplacedKeys: Set<Long>)
    private data class SceneLines(val identity: CameraSceneIdentity, val lines: List<CameraSceneLine>)

    private var bundled: Archive? = null

    @Synchronized
    fun load(context: Context): CameraSceneIndex {
        val reference = reference(context)
        val local = File(context.filesDir, LOCAL_ARCHIVE)
        val measured = if (local.isFile) runCatching { measured(context, local, reference) }
            .onFailure { Log.w("PortalCamera", "Sahne zaman paketi okunamadı", it) }.getOrDefault(emptyList())
            else emptyList()
        return index(reference, measured)
    }

    @Synchronized
    fun forLiveAudio(context: Context) = reference(context).let { CameraSceneIndex(it.scenes, it.unplacedKeys) }

    @Synchronized
    fun install(context: Context, uri: Uri): CameraSceneIndex {
        val pending = File.createTempFile("camera-timings-", ".part", context.filesDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                pending.outputStream().use { copyLimited(input, it, GtaMissionPack.MAX_ARCHIVE_BYTES) }
            } ?: throw IOException("Zaman paketi açılamadı.")
            GtaMissionPack.validate(pending)
            val reference = reference(context)
            val measured = measured(context, pending, reference)
            if (measured.isEmpty()) throw IOException("Türkçe karşılığı ve zaman kodları olan ardışık replik bulunamadı.")
            val result = index(reference, measured)
            Files.move(pending.toPath(), File(context.filesDir, LOCAL_ARCHIVE).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            return result
        } finally {
            pending.delete()
        }
    }

    private fun index(reference: Archive, measured: List<CameraScene>): CameraSceneIndex {
        val measuredIds = measured.mapTo(hashSetOf()) { it.identity.missionId to it.identity.sceneId }
        return CameraSceneIndex(measured + reference.scenes.filter {
            (it.identity.missionId to it.identity.sceneId) !in measuredIds
        }, reference.unplacedKeys)
    }

    private fun reference(context: Context): Archive {
        bundled?.let { return it }
        val asset = context.assets.list("").orEmpty().singleOrNull {
            it.startsWith(ASSET_PREFIX) && it.endsWith(".zip")
        } ?: return Archive(emptyList(), emptySet())
        val staged = File.createTempFile("camera-conversations-", ".zip", context.cacheDir)
        try {
            context.assets.open(asset).use { input ->
                staged.outputStream().use { copyLimited(input, it, GtaMissionPack.MAX_ARCHIVE_BYTES) }
            }
            val unplaced = hashSetOf<Long>()
            val scenes = read(staged, bundled = true, unplacedKeys = unplaced).map { CameraScene.from(it.identity, it.lines) }
            return Archive(scenes, unplaced).also { bundled = it }
        } finally {
            staged.delete()
        }
    }

    private fun measured(context: Context, file: File, reference: Archive): List<CameraScene> {
        val scenes = read(file, bundled = false).filter { scene ->
            scene.lines.size >= 2 && scene.lines.all { it.startMs != null && it.endMs != null }
        }
        val keys = scenes.flatMap { scene -> scene.lines.filter { it.caption.turkish.isBlank() }.mapNotNull { it.key } }.toSet()
        val archiveText = reference.scenes.flatMap { scene ->
            scene.cues.mapNotNull { cue ->
                val key = cue.line.key?.takeIf { it in keys } ?: return@mapNotNull null
                (scene.identity.missionId to key) to cue.line.caption.turkish
            }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, choices) -> choices.distinct().singleOrNull() }
        val dictionary = runCatching { ImportedGamePack.gtaTranslations(context, keys) }.getOrDefault(emptyMap())
        return scenes.mapNotNull { (identity, lines) ->
            val translated = lines.sortedBy { it.startMs }.map { line ->
                if (line.caption.turkish.isNotBlank()) line else {
                    val text = line.key?.let { archiveText[identity.missionId to it] ?: dictionary[it] }.orEmpty()
                    line.copy(caption = line.caption.copy(turkish = label(text, line.speaker)))
                }
            }
            CameraScene.from(identity, translated).takeUnless { it.estimated }
        }
    }

    private fun read(file: File, bundled: Boolean, unplacedKeys: MutableSet<Long>? = null): List<SceneLines> =
        ZipFile(file).use { zip ->
            val catalog = zip.getInputStream(zip.getEntry("catalog.json")).bufferedReader().use { JSONObject(it.readText()) }
            catalog.getJSONArray("missions").objects().filter { it.text("searchTarget") == null }.flatMap { mission ->
                val missionId = mission.getString("id")
                val entry = zip.getEntry("texts/$missionId.json") ?: return@flatMap emptyList()
                val records = zip.getInputStream(entry).bufferedReader().use { JSONArray(it.readText()) }
                val rows = records.objects().filter { it.optString("type") == "dialogue" }.groupBy { it.optString("sceneId") }
                val sceneField = if (bundled) "dialogueScenes" else "scenes"
                val labels = mission.optJSONArray(sceneField)?.objects().orEmpty().associateBy { it.getString("id") }
                rows.mapNotNull { (id, lines) ->
                    val label = labels[id]
                    if (label == null || bundled && !id.startsWith("timeline-")) {
                        unplacedKeys?.let { lines.mapNotNullTo(it, ::key) }
                        return@mapNotNull null
                    }
                    val cinematic = label.optString("category") == "cinematic"
                    val identity = CameraSceneIdentity(missionId, id, mission.getString("titleTr"),
                        label.getString("titleTr"), cinematic)
                    SceneLines(identity, lines.map(::line))
                }
            }
        }

    private fun line(row: JSONObject): CameraSceneLine {
        val english = row.text("en").orEmpty()
        val speaker = row.text("speaker")?.takeUnless {
            it.equals("NPC", ignoreCase = true) || it.contains("belirsiz", ignoreCase = true)
        }
        val turkish = row.text("tr").orEmpty()
        return CameraSceneLine(
            key(row), CameraCaption(label(turkish, speaker), english),
            row.optLong("startMs", -1).takeIf { it >= 0 },
            row.optLong("endMs", -1).takeIf { it >= 0 },
            speaker,
        )
    }

    private fun label(turkish: String, speaker: String?): String {
        val labeled = if (turkish.isNotEmpty() && speaker != null && Gta6Profile.speakerName(turkish) == null) {
            "$speaker: $turkish"
        } else turkish
        return Gta6Profile.localizeSpeaker(labeled)
    }

    private fun key(row: JSONObject): Long? =
        row.text("subtitleKey")?.let(PackKey::number) ?: row.text("en")?.let(PackKey::keyNumber)

    private fun JSONObject.text(field: String) = if (isNull(field)) null else optString(field).trim().takeIf(String::isNotEmpty)
    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
}
