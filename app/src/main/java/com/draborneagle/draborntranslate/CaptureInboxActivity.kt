// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class CaptureInboxActivity : Activity() {
    private val disk = Executors.newSingleThreadExecutor()
    private val thumbnails = Executors.newFixedThreadPool(2)
    private val images = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private lateinit var adapter: CapturesAdapter
    private lateinit var empty: TextView
    private lateinit var mode: TextView
    private lateinit var auto: Button
    private lateinit var access: Button
    private lateinit var host: FrameLayout
    private lateinit var gallery: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var selectButton: Button
    private lateinit var deleteBar: LinearLayout
    private lateinit var selectionLabel: TextView
    private lateinit var deleteButton: Button
    private var selecting = false
    private val selectedItems = linkedSetOf<Uri>()
    private val deletion by lazy { CaptureMediaDeletion(this, disk, ::mediaRemovalChanged) }
    private val filters = mutableListOf<Button>()
    private var filter = CaptureFilter.ALL
    private var tiles = emptyList<CaptureTile>()
    private var clip: CaptureClipScreen? = null
    private var fullScreen = false
    private var inForeground = false
    private var returnOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var normalSystemUi = 0
    private var normalBarsBehavior = 0
    private var detailState: ClipStatus? = null
    private var detailResult: ClipTranscript? = null
    private var refresh = 0
    private val mediaChanged = { reload() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        normalSystemUi = window.decorView.systemUiVisibility
        if (Build.VERSION.SDK_INT >= 30) {
            normalBarsBehavior = window.insetsController?.systemBarsBehavior ?: WindowInsetsController.BEHAVIOR_DEFAULT
        }
        returnOrientation = savedInstanceState?.getInt("clipReturnOrientation", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        host = FrameLayout(this)
        val screen = stack().also { gallery = it }
        host.addView(screen, FrameLayout.LayoutParams(-1, -1))
        pageRoot(host, Palette.purple)
        screen.addView(titleBar("PS App yakalamaları", Palette.mint).apply {
            selectButton = press("Seç") {
                if (!deletion.busy) {
                    selecting = !selecting
                    selectedItems.clear()
                    renderSelection()
                }
            }
            addView(selectButton, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        })
        val tools = stack().apply { setPadding(dp(16), dp(6), dp(16), dp(5)) }
        screen.addView(tools)
        tools.addView(row().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF214956.toInt(), 0xFF2A2D58.toInt(), 0xFF482A63.toInt())).apply {
                cornerRadius = dp(23).toFloat()
                setStroke(dp(1), 0xFF625180.toInt())
            }
            setPadding(dp(15), dp(10), dp(12), dp(10))
            addView(stack().apply {
                addView(copy("Yakalama galerisi", 22, Palette.white, true))
                addBelow(copy("Fotoğraf ve klipleri Türkçe oku", 13, 0xFFD9D6F5.toInt()), 2)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(glyph(R.drawable.ic_capture_album, Palette.mint).apply {
                background = blend(0xFF27515A.toInt(), 0xFF644286.toInt(), 14)
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }, LinearLayout.LayoutParams(dp(52), dp(49)))
        })
        val statusCard = stack().apply {
            setPadding(dp(11), dp(6), dp(8), dp(6))
            background = blend(0xFF183C42.toInt(), 0xFF25264C.toInt(), 17)
        }
        mode = copy("", 13, Palette.white, true)
        auto = press("Aç", Palette.mint) { toggleAutomatic() }
        statusCard.addView(row().apply {
            addView(mode, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
            addView(auto, LinearLayout.LayoutParams(-2, -2))
        })
        access = press("Fotoğraf ve video izni") { requestMedia(enable = false) }.apply { visibility = View.GONE }
        statusCard.addBelow(access, 4)
        tools.addBelow(statusCard, 7)

        tools.addBelow(row().apply {
            addView(press("PS App’i aç", Palette.peach) { launchPlayStation() },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(7) })
            addView(press("Dosya seç", Palette.purple) { chooseCapture() }, LinearLayout.LayoutParams(0, -2, 1f))
        }, 7)

        controls = row().apply {
            setPadding(dp(16), dp(2), dp(16), dp(6))
            CaptureFilter.entries.forEachIndexed { index, kind ->
                val button = press(kind.label) { setFilter(kind) }.apply { textSize = 13f }
                filters += button
                addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index < CaptureFilter.entries.lastIndex) marginEnd = dp(6)
                })
            }
        }
        screen.addView(controls)
        deleteBar = row().apply {
            setPadding(dp(16), dp(1), dp(16), dp(6))
            selectionLabel = copy("", 14, Palette.white, true)
            addView(selectionLabel, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            deleteButton = press("Sil", Palette.peach) { deletion.askToRemove(selectedItems) }
            addView(deleteButton, LinearLayout.LayoutParams(-2, -2))
        }
        screen.addView(deleteBar)
        val gridArea = FrameLayout(this)
        screen.addView(gridArea, LinearLayout.LayoutParams(-1, 0, 1f))
        empty = copy("Yakalamalar yükleniyor…").apply {
            gravity = Gravity.CENTER
            setPadding(dp(26), dp(12), dp(26), dp(12))
        }
        gridArea.addView(empty, FrameLayout.LayoutParams(-1, -1))
        adapter = CapturesAdapter()
        val grid = GridView(this).apply {
            numColumns = if (resources.configuration.screenWidthDp >= 600) 3 else 2
            horizontalSpacing = dp(10)
            verticalSpacing = dp(10)
            setPadding(dp(16), dp(2), dp(16), dp(16))
            clipToPadding = false
            this.adapter = this@CaptureInboxActivity.adapter
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            emptyView = empty
            setOnItemClickListener { _, _, position, _ ->
                val selected = this@CaptureInboxActivity.adapter.getItem(position)
                if (selecting) selectItem(selected.capture.uri) else open(selected.capture)
            }
            setOnItemLongClickListener { _, _, position, _ ->
                if (!deletion.busy) {
                    selecting = true
                    selectItem(this@CaptureInboxActivity.adapter.getItem(position).capture.uri)
                }
                true
            }
        }
        gridArea.addView(grid, FrameLayout.LayoutParams(-1, -1))
        deletion.restore(savedInstanceState)
        selecting = savedInstanceState?.getBoolean("captureSelecting") == true || deletion.busy
        savedInstanceState?.getStringArrayList("captureSelected").orEmpty().map(Uri::parse)
            .filter { CaptureMediaDeletion.isMediaItem(it) }.forEach(selectedItems::add)
        filter = savedInstanceState?.getString("captureFilter")
            ?.let { value -> CaptureFilter.entries.firstOrNull { it.name == value } } ?: CaptureFilter.ALL
        setFilter(filter)
        savedInstanceState?.getString("clipUri")?.let { value ->
            val item = SavedCapture(Uri.parse(value), savedInstanceState.getString("clipName") ?: "Klip", true,
                savedInstanceState.getLong("clipModified"), savedInstanceState.getLong("clipSize"),
                savedInstanceState.getLong("clipAdded"), savedInstanceState.getLong("clipDuration"))
            presentClip(item, ClipPlaybackState(savedInstanceState.getBoolean("clipFullScreen"),
                savedInstanceState.getInt("clipPosition"), savedInstanceState.getBoolean("clipPlaying"),
                savedInstanceState.getInt("clipLanguage")))
        }
    }

    override fun onStart() {
        super.onStart()
        CaptureInbox.observe(this, mediaChanged)
    }

    override fun onResume() {
        super.onResume()
        inForeground = true
        clip?.resume()
        deletion.resume()
        CaptureInbox.watch(this)
        CaptureInbox.enqueue(this)
        reload()
    }

    override fun onStop() {
        CaptureInbox.removeObserver(this, mediaChanged)
        super.onStop()
    }

    override fun onPause() {
        inForeground = false
        clip?.pause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && fullScreen) setClipSystemBars(true)
    }

    private fun reload() {
        if (isDestroyed || isFinishing) return
        val selected = clip
        if (selected != null) {
            val state = CaptureClipStore.status(this, selected.capture)
            if (state != detailState) {
                if (detailState?.revision != state.revision) detailResult = null
                detailState = state
                if (!state.working) {
                    disk.execute {
                        val result = CaptureClipStore.read(this, selected.capture)
                        runOnUiThread {
                            if (clip !== selected || detailState != state) return@runOnUiThread
                            detailResult = result
                            selected.update(state, result)
                        }
                    }
                }
                selected.update(state, detailResult)
            }
            return
        }
        val enabled = CaptureInbox.enabled(this)
        val readable = CaptureInbox.canRead(this)
        val full = CaptureInbox.fullAccess(this)
        mode.text = when {
            !readable -> "Otomatik çeviri için medya izni gerekli"
            !full -> "Yeni klipler için tam medya izni gerekli"
            enabled -> "Otomatik çeviri açık\nFotoğraf ve klipler"
            else -> "Otomatik çeviri kapalı"
        }
        auto.text = if (enabled && readable) "Durdur" else "Aç"
        auto.contentDescription = if (enabled && readable) "Otomatik çeviriyi durdur" else "Otomatik çeviriyi aç"
        access.visibility = if (!full) View.VISIBLE else View.GONE
        val request = ++refresh
        disk.execute {
            val current = CaptureInbox.processing
            val rows = CaptureInbox.items(this).map { capture ->
                if (capture.video) {
                    val state = CaptureClipStore.status(this, capture)
                    return@map CaptureTile(capture, state.label(enabled), state.stage == ClipStage.READY,
                        state.working, state.progress)
                }
                val result = CaptureInbox.cached(this, capture)
                val count = result?.count { it.turkish != null } ?: 0
                val caption = when {
                    count > 0 -> "$count çeviri"
                    current == capture.key -> "Çevriliyor…"
                    result != null && result.isEmpty() -> "Yazı bulunamadı"
                    result != null -> "Metin okundu"
                    else -> if (enabled) "Sırada" else "Çevirmek için aç"
                }
                CaptureTile(capture, caption, count > 0, current == capture.key)
            }
            runOnUiThread {
                if (isDestroyed || request != refresh) return@runOnUiThread
                tiles = rows
                if (!deletion.busy) {
                    val visible = rows.mapTo(hashSetOf()) { it.capture.uri }
                    selectedItems.retainAll(visible)
                }
                showFiltered(readable)
            }
        }
    }

    private fun setFilter(value: CaptureFilter) {
        filter = value
        filters.forEachIndexed { index, button ->
            val selected = index == value.ordinal
            button.isSelected = selected
            val accent = when (index) {
                CaptureFilter.CLIPS.ordinal -> Palette.purple
                CaptureFilter.PICTURES.ordinal -> Palette.peach
                else -> Palette.mint
            }
            button.setTextColor(if (selected) Palette.background else Palette.white)
            button.background = RippleDrawable(ColorStateList.valueOf(0x3376E4FF),
                filled(if (selected) accent else 0xFF1C233D.toInt(), 13, if (selected) null else Palette.border), null)
        }
        showFiltered(CaptureInbox.canRead(this))
    }

    private fun showFiltered(readable: Boolean) {
        empty.text = if (!readable) "Galeri için medya izni ver veya Dosya seç’e dokun."
            else when (filter) {
                CaptureFilter.ALL -> "PS App’te bir yakalamayı açıp İndir’e dokun."
                CaptureFilter.CLIPS -> "Henüz klip yok. PS App’ten bir klip indir."
                CaptureFilter.PICTURES -> "Henüz kaydedilmiş fotoğraf yok."
            }
        adapter.submit(tiles.filter { filter == CaptureFilter.ALL || it.capture.video == (filter == CaptureFilter.CLIPS) })
        renderSelection()
    }

    private fun selectItem(uri: Uri) {
        if (deletion.busy || !CaptureMediaDeletion.isMediaItem(uri)) return
        if (!selectedItems.add(uri)) selectedItems.remove(uri)
        renderSelection()
    }

    private fun renderSelection() {
        val busy = deletion.busy
        selectButton.text = if (selecting) "Bitti" else "Seç"
        selectButton.contentDescription = if (selecting) "Seçim modunu kapat" else "Silinecek yakalamaları seç"
        selectButton.isEnabled = !busy && (tiles.isNotEmpty() || selecting)
        deleteBar.visibility = if (selecting) View.VISIBLE else View.GONE
        selectionLabel.text = when {
            busy -> "Silme işlemi sürüyor…"
            selectedItems.isEmpty() -> "Silmek istediğin yakalamaları seç"
            else -> "${selectedItems.size} yakalama seçili"
        }
        deleteButton.isEnabled = !busy && selectedItems.isNotEmpty()
        adapter.notifyDataSetChanged()
    }

    private fun mediaRemovalChanged(removed: Set<Uri>) {
        if (removed.isNotEmpty()) {
            selectedItems.removeAll(removed)
            if (selectedItems.isEmpty()) selecting = false
            tiles = tiles.filterNot { it.capture.uri in removed }
        }
        showFiltered(CaptureInbox.canRead(this))
        if (!deletion.busy) reload()
    }

    private fun toggleAutomatic() {
        if (CaptureInbox.enabled(this) && CaptureInbox.canRead(this)) {
            CaptureInbox.setEnabled(this, false)
            reload()
        } else if (CaptureInbox.canRead(this)) enableAutomatic()
        else requestMedia(enable = true)
    }

    private fun requestMedia(enable: Boolean) {
        requestPermissions(CaptureInbox.permissions(), if (enable) ENABLE_AUTO_PERMISSION else MEDIA_PERMISSION)
    }

    private fun enableAutomatic() {
        CaptureInbox.setEnabled(this, true)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION)
        }
        reload()
    }

    @Deprecated("Android permission callback")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == ENABLE_AUTO_PERMISSION && CaptureInbox.canRead(this)) {
            enableAutomatic()
        } else {
            CaptureInbox.watch(this)
            CaptureInbox.enqueue(this)
            reload()
        }
    }

    private fun launchPlayStation() {
        val app = packageManager.getLaunchIntentForPackage("com.scee.psxandroid")
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.scee.psxandroid"))
        runCatching { startActivity(app) }
    }

    @Suppress("DEPRECATION")
    private fun chooseCapture() {
        startActivityForResult(mediaPicker(), PICK_CAPTURE)
    }

    @Deprecated("Android activity result callback")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (deletion.handleResult(code, result)) return
        if (code != PICK_CAPTURE || result != RESULT_OK) return
        val uri = data?.data ?: return
        val video = contentResolver.getType(uri)?.startsWith("video/") == true
        if (video) runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        open(SavedCapture(uri, if (video) "Seçilen klip" else "Seçilen görüntü", video, 0, 0))
    }

    private fun open(item: SavedCapture) {
        if (!item.video) {
            startActivity(captureIntent(item))
            return
        }
        presentClip(item, ClipPlaybackState())
    }

    private fun presentClip(item: SavedCapture, state: ClipPlaybackState) {
        clip?.let { previous ->
            previous.close()
            host.removeView(previous.root)
        }
        val screen = CaptureClipScreen(this, item, state, ::closeClip, ::enterFullScreen) { atMs ->
            startActivity(captureIntent(item).putExtra("captureFrameAtMs", atMs))
        }
        clip = screen
        detailState = null
        detailResult = null
        gallery.visibility = View.GONE
        host.addView(screen.root, FrameLayout.LayoutParams(-1, -1))
        if (inForeground) screen.resume()
        if (state.fullScreen != fullScreen) {
            fullScreen = state.fullScreen
            setClipSystemBars(fullScreen)
            val orientation = if (fullScreen) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else returnOrientation
            if (requestedOrientation != orientation) requestedOrientation = orientation
        }
        if (CaptureClipStore.status(this, item).stage == ClipStage.IDLE) CaptureClipStore.request(this, item)
        reload()
    }

    private fun enterFullScreen() {
        val screen = clip ?: return
        if (fullScreen) return
        returnOrientation = requestedOrientation
        presentClip(screen.capture, screen.snapshot().copy(fullScreen = true))
    }

    @Suppress("DEPRECATION")
    private fun setClipSystemBars(hidden: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController ?: return
            if (hidden) {
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.systemBars())
            } else {
                controller.show(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior = normalBarsBehavior
            }
        } else {
            window.decorView.systemUiVisibility = if (hidden) normalSystemUi or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else normalSystemUi
        }
    }

    private fun closeClip() {
        val screen = clip ?: return
        if (fullScreen) {
            presentClip(screen.capture, screen.snapshot().copy(fullScreen = false))
            return
        }
        screen.close()
        host.removeView(screen.root)
        clip = null
        gallery.visibility = View.VISIBLE
        reload()
    }

    @Deprecated("Android navigation callback")
    override fun onBackPressed() {
        if (clip != null) closeClip()
        else if (selecting && !deletion.busy) {
            selecting = false
            selectedItems.clear()
            renderSelection()
        } else if (!deletion.busy) super.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("captureFilter", filter.name)
        outState.putBoolean("captureSelecting", selecting)
        outState.putStringArrayList("captureSelected", ArrayList(selectedItems.map(Uri::toString)))
        deletion.save(outState)
        clip?.let { screen ->
            val it = screen.capture
            outState.putString("clipUri", it.uri.toString())
            outState.putString("clipName", it.name)
            outState.putLong("clipModified", it.modified)
            outState.putLong("clipSize", it.size)
            outState.putLong("clipAdded", it.added)
            outState.putLong("clipDuration", it.durationMs)
            val state = screen.snapshot()
            outState.putBoolean("clipFullScreen", state.fullScreen)
            outState.putInt("clipPosition", state.position)
            outState.putBoolean("clipPlaying", state.playing)
            outState.putInt("clipLanguage", state.language)
            outState.putInt("clipReturnOrientation", returnOrientation)
        }
    }

    override fun onDestroy() {
        refresh++
        clip?.close()
        disk.shutdownNow()
        thumbnails.shutdownNow()
        images.evictAll()
        super.onDestroy()
    }

    private fun thumbnail(capture: SavedCapture, target: ImageView) {
        val key = capture.key
        if (target.tag == key) return
        target.tag = key
        val cached = images.get(key)
        target.setImageBitmap(cached)
        if (cached != null) return
        thumbnails.execute {
            val bitmap = runCatching { contentResolver.loadThumbnail(capture.uri, Size(500, 282), null) }.getOrNull()
                ?: if (capture.video) null else runCatching {
                    val src = ImageDecoder.createSource(contentResolver, capture.uri)
                    ImageDecoder.decodeBitmap(src) { decoder, _, _ -> decoder.setTargetSampleSize(4) }
                }.getOrNull()
            if (bitmap == null) return@execute
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                images.put(key, bitmap)
                if (target.tag == key) target.setImageBitmap(bitmap)
            }
        }
    }

    private enum class CaptureFilter(val label: String) { ALL("Tümü"), CLIPS("Klipler"), PICTURES("Fotoğraflar") }

    private data class CaptureTile(
        val capture: SavedCapture, val status: String, val ready: Boolean,
        val processing: Boolean, val percent: Int = 0,
    )

    private inner class CapturesAdapter : BaseAdapter() {
        private var tiles = emptyList<CaptureTile>()

        fun submit(next: List<CaptureTile>) {
            if (tiles == next) return
            tiles = next
            notifyDataSetChanged()
        }

        override fun getCount(): Int = tiles.size
        override fun getItem(position: Int): CaptureTile = tiles[position]
        override fun getItemId(position: Int): Long = tiles[position].capture.uri.lastPathSegment?.toLongOrNull()
            ?: position.toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val tile = recycled as? CaptureCell ?: CaptureCell()
            val model = getItem(position)
            tile.bind(model, newest = position == 0)
            return tile
        }
    }

    private inner class CaptureCell : LinearLayout(this@CaptureInboxActivity) {
        private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val type = copy("", 11, Palette.white, true)
        private val marked = copy("", 16, Palette.white, true).apply { gravity = Gravity.CENTER }
        private val timestamp = copy("", 13, Palette.white, true)
        private val state = copy("", 12)
        private val progress = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)

        init {
            orientation = VERTICAL
            background = filled(Palette.surface, 15, Palette.border)
            clipToOutline = true
            val preview = object : FrameLayout(context) {
                override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                    val side = View.MeasureSpec.getSize(widthSpec)
                    super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(side * 9 / 16, View.MeasureSpec.EXACTLY))
                }
            }.apply {
                setBackgroundColor(0xFF2A3855.toInt())
                addView(glyph(R.drawable.ic_capture_album, Palette.blue),
                    FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
                addView(image, FrameLayout.LayoutParams(-1, -1))
                addView(type.apply {
                    setPadding(dp(7), dp(2), dp(7), dp(2))
                    background = filled(0xE512192B.toInt(), 8)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START)
                    .apply { topMargin = dp(6); marginStart = dp(6) })
                addView(marked, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(6)
                    marginEnd = dp(6)
                })
            }
            addView(preview, LayoutParams(-1, -2))
            addView(stack().apply {
                setPadding(dp(9), dp(8), dp(9), dp(9))
                addView(timestamp)
                addBelow(state, 2)
                addBelow(progress, 3)
            }, LayoutParams(-1, -2))
        }

        fun bind(item: CaptureTile, newest: Boolean) {
            val data = item.capture
            val kind = if (data.video) {
                val total = data.durationMs / 1000
                if (total > 0) "▶ %d:%02d".format(Locale.ROOT, total / 60, total % 60) else "▶ Klip"
            } else if (newest) "En yeni" else "Görüntü"
            type.text = kind
            timestamp.text = captureDate(data.added)
            state.text = item.status
            val accent = if (data.video) Palette.purple else Palette.mint
            type.setTextColor(accent)
            state.setTextColor(if (item.ready || item.processing) accent else Palette.quiet)
            progress.visibility = if (data.video && item.processing) View.VISIBLE else View.GONE
            progress.progressTintList = ColorStateList.valueOf(accent)
            progress.progress = item.percent
            val chosen = selecting && data.uri in selectedItems
            marked.visibility = if (selecting) View.VISIBLE else View.GONE
            marked.text = if (chosen) "✓" else ""
            marked.background = filled(if (chosen) Palette.mint else 0xE512192B.toInt(), 14, Palette.mint)
            marked.setTextColor(if (chosen) Palette.background else Palette.white)
            background = if (chosen) filled(Palette.surface, 15, Palette.mint)
                else blend(if (data.video) 0xFF2C244B.toInt() else 0xFF203447.toInt(), Palette.surface, 15)
            val selection = if (chosen) " · Seçili" else ""
            contentDescription = "$kind · ${timestamp.text} · ${state.text}$selection"
            tag = "capture:${data.uri}"
            thumbnail(data, image)
        }
    }

    companion object {
        private const val MEDIA_PERMISSION = 41
        private const val PICK_CAPTURE = 42
        private const val NOTIFICATION_PERMISSION = 43
        private const val ENABLE_AUTO_PERMISSION = 44
    }
}

internal fun Activity.captureIntent(capture: SavedCapture) = Intent(this, FocusActivity::class.java).apply {
    action = Intent.ACTION_VIEW
    setDataAndType(capture.uri, if (capture.video) "video/*" else "image/*")
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    putExtra("captureName", capture.name)
    putExtra("captureModified", capture.modified)
    putExtra("captureSize", capture.size)
    putExtra("captureAdded", capture.added)
}

internal fun mediaPicker() = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
    type = "*/*"
    addCategory(Intent.CATEGORY_OPENABLE)
    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
}

internal fun captureDate(seconds: Long): String =
    if (seconds <= 0) "Tarih bilinmiyor"
    else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.forLanguageTag("tr-TR"))
        .format(Date(seconds * 1_000L))
