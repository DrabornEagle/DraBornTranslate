// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import java.util.concurrent.Executor

/** Deletes only the individual MediaStore rows selected in the captures gallery. */
internal class CaptureMediaDeletion(
    private val activity: Activity,
    private val disk: Executor,
    private val changed: (Set<Uri>) -> Unit,
) {
    private var trashChoice = emptyList<Uri>()
    private val legacyQueue = ArrayDeque<Uri>()
    private val legacyRemoved = linkedSetOf<Uri>()
    private var waitingForLegacy = false
    private var legacyTaskRunning = false
    private var legacyFailed = 0
    val busy: Boolean get() = trashChoice.isNotEmpty() || legacyQueue.isNotEmpty()

    fun askToRemove(selected: Collection<Uri>) {
        if (busy) return
        val items = selected.filter(::isMediaItem).distinct()
        if (items.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val request = MediaStore.createTrashRequest(activity.contentResolver, items, true)
                trashChoice = items
                launch(request.intentSender, TRASH)
                changed(emptySet())
            } catch (failure: Exception) {
                trashChoice = emptyList()
                message("Yakalamalar çöp kutusuna taşınamadı.")
                changed(emptySet())
            }
        } else {
            // Android 10 has no MediaStore trash operation. Confirm before accepting a permanent removal.
            AlertDialog.Builder(activity).setTitle("Yakalamaları sil")
                .setMessage("${items.size} seçili yakalama cihazdan kalıcı olarak silinecek.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Sil") { _, _ ->
                    legacyQueue.addAll(items)
                    changed(emptySet())
                    deleteNext()
                }.show()
        }
    }

    @Suppress("DEPRECATION")
    private fun launch(sender: IntentSender, code: Int) {
        activity.startIntentSenderForResult(sender, code, null, 0, 0, 0)
    }

    fun handleResult(code: Int, result: Int): Boolean = when (code) {
        TRASH -> {
            val removed = if (result == Activity.RESULT_OK) trashChoice.toSet() else emptySet()
            trashChoice = emptyList()
            if (removed.isNotEmpty()) message("${removed.size} yakalama çöp kutusuna taşındı.")
            changed(removed)
            true
        }
        LEGACY_PERMISSION -> {
            if (waitingForLegacy) {
                waitingForLegacy = false
                if (result == Activity.RESULT_OK) deleteNext(retry = true)
                else {
                    legacyQueue.removeFirstOrNull()
                    legacyFailed++
                    deleteNext()
                }
            }
            true
        }
        else -> false
    }

    private fun deleteNext(retry: Boolean = false) {
        if (activity.isDestroyed || legacyTaskRunning || waitingForLegacy) return
        val uri = legacyQueue.firstOrNull()
        if (uri == null) {
            finishLegacy()
            return
        }
        legacyTaskRunning = true
        disk.execute {
            var approval: IntentSender? = null
            val removed = try {
                activity.contentResolver.delete(uri, null, null) > 0
            } catch (failure: RecoverableSecurityException) {
                if (!retry) approval = failure.userAction.actionIntent.intentSender
                false
            } catch (failure: Exception) {
                false
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                legacyTaskRunning = false
                val confirmation = approval
                if (confirmation != null) {
                    try {
                        waitingForLegacy = true
                        launch(confirmation, LEGACY_PERMISSION)
                        return@runOnUiThread
                    } catch (failure: Exception) {
                        waitingForLegacy = false
                    }
                }
                legacyQueue.removeFirstOrNull()
                if (removed) legacyRemoved.add(uri) else legacyFailed++
                deleteNext()
            }
        }
    }

    private fun finishLegacy() {
        val removed = legacyRemoved.toSet()
        if (removed.isNotEmpty()) message("${removed.size} yakalama silindi.")
        if (legacyFailed > 0) message("${legacyFailed} yakalama silinemedi.")
        legacyRemoved.clear()
        legacyFailed = 0
        changed(removed)
    }

    fun save(state: Bundle) {
        state.putStringArrayList("captureTrash", ArrayList(trashChoice.map(Uri::toString)))
        state.putStringArrayList("captureDeleteQueue", ArrayList(legacyQueue.map(Uri::toString)))
        state.putStringArrayList("captureDeleteRemoved", ArrayList(legacyRemoved.map(Uri::toString)))
        state.putBoolean("captureDeleteApproval", waitingForLegacy)
        state.putInt("captureDeleteFailed", legacyFailed)
    }

    fun restore(state: Bundle?) {
        if (state == null) return
        fun ids(key: String) = state.getStringArrayList(key).orEmpty().map(Uri::parse).filter(::isMediaItem)
        trashChoice = ids("captureTrash")
        legacyQueue.addAll(ids("captureDeleteQueue"))
        legacyRemoved.addAll(ids("captureDeleteRemoved"))
        waitingForLegacy = legacyQueue.isNotEmpty() && state.getBoolean("captureDeleteApproval")
        legacyFailed = state.getInt("captureDeleteFailed")
    }

    fun resume() {
        if (legacyQueue.isNotEmpty() && !waitingForLegacy) deleteNext()
    }

    private fun message(text: String) {
        if (!activity.isDestroyed) Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TRASH = 54
        private const val LEGACY_PERMISSION = 55
        private val itemPath = Regex("""^/[^/]+/(?:images|video)/media/[0-9]+$""")

        fun isMediaItem(uri: Uri): Boolean =
            isMediaItemPath(uri.scheme, uri.authority, uri.path)

        internal fun isMediaItemPath(scheme: String?, authority: String?, path: String?): Boolean =
            scheme == "content" && authority == MediaStore.AUTHORITY && path != null && itemPath.matches(path)
    }
}
