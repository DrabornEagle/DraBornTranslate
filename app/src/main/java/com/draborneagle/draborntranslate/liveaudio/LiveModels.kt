// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

internal data class ModelFile(val name: String, val url: String, val bytes: Long, val hash: String)
internal data class SpeechModel(
    val id: String,
    val title: String,
    val version: String,
    val description: String,
    val ramMb: Int,
    val files: List<ModelFile>,
    val kind: String = "zipformer",
    val assetDirectory: String? = null,
) {
    val bytes = files.sumOf { it.bytes }
}

internal object LiveModels {
    private val jobs = ConcurrentHashMap<String, Transfer>()
    private val worker = Executors.newSingleThreadExecutor()
    private val verified = ConcurrentHashMap<String, Pair<Long, Long>>()
    private var cached: List<SpeechModel>? = null
    private val lock = Any()

    data class Transfer(val percent: Int, val error: String? = null)
    fun progress(id: String): Transfer? = jobs[id]
    fun busy(id: String) = jobs[id]?.error == null && jobs.containsKey(id)

    fun catalog(context: Context): List<SpeechModel> = synchronized(lock) {
        cached ?: context.assets.open("live-audio/models.json").bufferedReader().use { reader ->
            val list = JSONObject(reader.readText()).getJSONArray("models")
            List(list.length()) { idx ->
                val model = list.getJSONObject(idx)
                val files = model.getJSONArray("files")
                SpeechModel(model.getString("id"), model.getString("title"), model.getString("version"),
                    model.getString("description"), model.getInt("ramMb"), List(files.length()) { index ->
                        val file = files.getJSONObject(index)
                        ModelFile(file.getString("name"), file.optString("url"), file.getLong("bytes"), file.getString("sha256"))
                    }, model.optString("kind", "zipformer"), model.optString("assetDirectory").takeIf(String::isNotBlank))
            }
        }.also { cached = it }
    }

    fun directory(context: Context, model: SpeechModel): File =
        File(context.noBackupFilesDir, "live-stt/" + model.id + "-" + model.version)

    fun available(context: Context, model: SpeechModel): Boolean {
        val directory = model.assetDirectory
        if (directory != null) {
            val assets = runCatching { context.assets.list(directory)?.toSet() }.getOrNull() ?: return false
            return model.files.all { it.name in assets }
        }
        return model.files.all { File(directory(context, model), it.name).length() == it.bytes }
    }

    fun memory(context: Context) = ActivityManager.MemoryInfo().also {
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
    }

    fun totalRamMb(context: Context): Long = memory(context).totalMem / (1024 * 1024)

    fun compatible(context: Context, model: SpeechModel): Boolean =
        Build.SUPPORTED_64_BIT_ABIS.any { it in setOf("arm64-v8a", "x86_64") } &&
            totalRamMb(context) >= if (model.kind == "translation") 4200 else model.ramMb + 1024L

    fun thermal(context: Context): Int = context.getSystemService(PowerManager::class.java).currentThermalStatus

    fun choose(context: Context, options: LiveOptions): SpeechModel? {
        val list = catalog(context).filter { it.kind != "translation" && compatible(context, it) && available(context, it) }
        if (options.model != "auto") list.firstOrNull { it.id == options.model }?.let { return it }
        val memory = memory(context)
        val smallModel = options.mode == LiveMode.FAST || memory.lowMemory ||
            memory.availMem < 620L * 1024 * 1024 || thermal(context) >= PowerManager.THERMAL_STATUS_MODERATE
        return list.firstOrNull { it.id == if (smallModel) "moonshine-tiny" else "moonshine-base" }
            ?: list.firstOrNull()
    }

    fun contextual(context: Context): SpeechModel? = catalog(context).firstOrNull { it.kind == "translation" }

    fun verify(context: Context, model: SpeechModel, cancelled: () -> Boolean): Boolean =
        if (model.assetDirectory != null) !cancelled() && available(context, model)
        else model.files.all { file -> valid(File(directory(context, model), file.name), file, cancelled) }

    fun download(context: Context, model: SpeechModel, replace: Boolean = false) {
        if (model.assetDirectory != null || !compatible(context, model)) return
        val app = context.applicationContext
        synchronized(lock) {
            if (busy(model.id)) return
            jobs[model.id] = Transfer(0)
        }
        worker.execute {
            val result = runCatching {
                val dir = directory(app, model)
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Model klasörü oluşturulamadı.")
                var done = 0L
                for (file in model.files) {
                    val target = File(dir, file.name)
                    val previous = File(dir, file.name + ".part")
                    if (!replace && valid(target, file)) {
                        done += file.bytes
                        continue
                    }
                    retrieve(previous, file) { count ->
                        jobs[model.id] = Transfer(((done + count) * 100 / model.bytes).toInt().coerceIn(0, 99))
                    }
                    if (!valid(previous, file)) {
                        previous.delete()
                        throw IOException("Model dosyası bütünlük denetiminden geçmedi.")
                    }
                    Files.move(previous.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                    done += file.bytes
                }
            }
            synchronized(lock) {
                if (result.isSuccess) jobs.remove(model.id)
                else jobs[model.id] = Transfer(0, result.exceptionOrNull()?.localizedMessage ?: "Model indirilemedi.")
            }
        }
    }

    fun remove(context: Context, model: SpeechModel): Boolean = synchronized(lock) {
        if (model.assetDirectory != null || busy(model.id)) return@synchronized false
        val removed = directory(context, model).deleteRecursively()
        if (removed) jobs.remove(model.id)
        removed
    }

    private fun valid(path: File, file: ModelFile, cancelled: () -> Boolean = { false }): Boolean {
        if (path.length() != file.bytes) return false
        val version = path.lastModified() to path.length()
        val stamp = path.absolutePath + ":" + file.hash
        if (verified[stamp] == version) return true
        val digest = MessageDigest.getInstance("SHA-256")
        path.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (!cancelled()) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        if (cancelled() || !digest.digest().joinToString("") { "%02x".format(it) }.equals(file.hash, true)) return false
        verified[stamp] = version
        return true
    }

    private fun retrieve(part: File, file: ModelFile, progress: (Long) -> Unit) {
        if (part.length() > file.bytes) part.delete()
        var existing = part.length()
        if (existing == file.bytes) return
        val connection = URI(file.url).toURL().openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (existing > 0) connection.setRequestProperty("Range", "bytes=" + existing + "-")
            when (val status = connection.responseCode) {
                200 -> existing = 0
                206 -> if (!connection.getHeaderField("Content-Range").orEmpty()
                        .startsWith("bytes " + existing + "-")) throw IOException("Model indirmesine devam edilemedi.")
                416 -> { part.delete(); throw IOException("Kısmi dosya sıfırlandı. İndirmeyi yeniden dene.") }
                else -> throw IOException("Model sunucusu HTTP " + status + " döndürdü.")
            }
            progress(existing)
            connection.inputStream.use { input ->
                part.outputStream(existing > 0).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        existing += count
                        if (existing > file.bytes) throw IOException("Model dosyası beklenenden büyük.")
                        output.write(buffer, 0, count)
                        progress(existing)
                    }
                    output.fd.sync()
                }
            }
            if (existing != file.bytes) throw IOException("İndirme kesildi. Kaldığı yerden sürdürülebilir.")
        } finally {
            connection.disconnect()
        }
    }

    private fun File.outputStream(append: Boolean) = java.io.FileOutputStream(this, append)
}
