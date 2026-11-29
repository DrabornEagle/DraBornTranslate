// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.util.Locale
import kotlin.math.roundToInt

internal data class ClipPlaybackState(
    val fullScreen: Boolean = false,
    val position: Int = 0,
    val playing: Boolean = false,
    val language: Int = 0,
)

internal class CaptureClipScreen(
    private val activity: Activity,
    val capture: SavedCapture,
    private val initial: ClipPlaybackState,
    back: () -> Unit,
    enterFullScreen: () -> Unit,
    openFrame: (Long) -> Unit,
) : AutoCloseable {
    val root = activity.stack()
    private val video = VideoView(activity)
    private val lens = FocusCanvas(activity).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val subtitle = activity.copy("", 16, Palette.white, true)
    private val timer = activity.copy("", 12, Palette.quiet)
    private val playback = activity.press("Oynat", Palette.mint) { togglePlayback() }
    private val seek = SeekBar(activity)
    private val status = activity.copy("", 14, Palette.white, true)
    private val details = activity.copy("", 12, Palette.quiet)
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal)
    private val retry = activity.press("Türkçeye çevir", Palette.purple) { CaptureClipStore.request(activity, capture) }
    private val transcript = ListView(activity)
    private val rows = CueRows()
    private val language = activity.press("Türkçe ▾") { chooseLanguage() }
    private val displaySelector = activity.press("Altyazı + Lens ▾") { chooseDisplayMode() }
    private val handler = Handler(Looper.getMainLooper())
    private var appearance = ClipSubtitleAppearance.load(activity)
    private var displayMode = ClipDisplayMode.load(activity)
    private var cues = emptyList<ClipText>()
    private var translatedCues = emptyList<ClipText>()
    private var opticalCues = emptyList<ClipText>()
    private var lensLines = emptyList<FocusText>()
    private var lensWidth = 0
    private var lensHeight = 0

    private enum class Language(val label: String) {
        TURKISH("Türkçe"), SOURCE("Orijinal"), BOTH("Çift dil"),
    }
    private var mode = Language.entries.getOrElse(initial.language) { Language.TURKISH }
    private var dragging = false
    private var prepared = false
    private var open = true
    private var foreground = false
    private var wantsPlayback = initial.playing
    private var playbackError = false
    private var requestedPosition: Int? = initial.position
    private var areaDialog: Dialog? = null
    private var appearanceDialog: Dialog? = null
    private var showing: ClipStatus? = null
    private var fullTop: View? = null
    private var fullBottom: View? = null
    private var fullControls = true
    private var placingSubtitle = false
    private var subtitleDrag: SubtitleDrag? = null
    private var movedSubtitle: ClipSubtitlePosition? = null
    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
    private val hideControls = Runnable {
        if (video.isPlaying && !dragging && subtitleDrag == null && !placingSubtitle &&
            appearanceDialog?.isShowing != true) setFullControls(false)
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!open || !foreground) return
            updatePlayback()
            if (video.isPlaying || dragging) handler.postDelayed(this, 120L)
        }
    }

    init {
        val player = FrameLayout(activity).apply {
            background = if (initial.fullScreen) activity.filled(Color.BLACK, 0)
                else activity.filled(0xff070914.toInt(), 18, Palette.border)
            clipToOutline = !initial.fullScreen
            addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(lens, FrameLayout.LayoutParams(-1, -1))
            addView(subtitle.apply {
                appearance.style(this)
                gravity = Gravity.CENTER
                maxLines = 4
                ellipsize = TextUtils.TruncateAt.END
                setPadding(activity.dp(10), activity.dp(6), activity.dp(10), activity.dp(6))
                visibility = View.GONE
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
            contentDescription = if (initial.fullScreen) "Klip. Oynatma kontrolleri" else "Klip. Yatay tam ekran aç"
            setOnClickListener {
                if (placingSubtitle) {
                    placingSubtitle = false
                    updatePlayback()
                } else if (initial.fullScreen) {
                    setFullControls(!fullControls)
                    scheduleControls()
                } else enterFullScreen()
            }
        }
        subtitle.setOnClickListener { player.performClick() }
        subtitle.setOnTouchListener { _, event -> moveSubtitle(event) }
        subtitle.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionSubtitle() }
        if (initial.fullScreen) fullScreen(player, back) else detail(player, back, openFrame)
        connectPlayer()
        languageText()
        displayText()
        update(CaptureClipStore.status(activity, capture), null)
    }

    private fun detail(player: FrameLayout, back: () -> Unit, openFrame: (Long) -> Unit) {
        root.setPadding(activity.dp(16), activity.dp(7), activity.dp(16), activity.dp(8))
        root.addView(activity.row().apply {
            addView(activity.backButton(Palette.purple, "Yakalamalara dön", back),
                LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
            addView(activity.copy("Klip çevirisi", 20, Palette.white, true).apply { isAccessibilityHeading = true },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = activity.dp(12) })
            addView(activity.press("Kareyi aç") {
                openFrame(playbackPosition().toLong())
            }, LinearLayout.LayoutParams(-2, -2))
        })
        val width = activity.resources.configuration.screenWidthDp - 32
        root.addView(player, LinearLayout.LayoutParams(-1, activity.dp((width * 9 / 16).coerceIn(132, 260))).apply {
            topMargin = activity.dp(10)
        })
        root.addBelow(transport(), 4)
        root.addBelow(activity.row().apply {
            addView(activity.press("Alanları seç", Palette.purple) { selectAreas() },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = activity.dp(7) })
            addView(activity.press("Altyazı ayarları") { editAppearance() }, LinearLayout.LayoutParams(0, -2, 1f))
        }, 5)
        root.addBelow(activity.stack().apply {
            background = activity.blend(0xff203a48.toInt(), 0xff242047.toInt(), 18)
            setPadding(activity.dp(13), activity.dp(8), activity.dp(13), activity.dp(8))
            addView(activity.row().apply {
                addView(status, LinearLayout.LayoutParams(0, -2, 1f))
                addView(displaySelector, LinearLayout.LayoutParams(-2, -2).apply { marginStart = activity.dp(6) })
            })
            addBelow(bar.apply { progressTintList = ColorStateList.valueOf(Palette.mint) }, 4)
            addBelow(details, 3)
            addBelow(retry, 6)
        }, 6)
        root.addBelow(activity.row().apply {
            addView(activity.copy("Zaman çizelgesi", 16, Palette.white, true).apply { isAccessibilityHeading = true },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(language, LinearLayout.LayoutParams(-2, -2))
        }, 5)
        root.addView(transcript.apply {
            adapter = rows
            divider = null
            setOnItemClickListener { _, _, index, _ ->
                if (prepared) seekTo(rows.getItem(index).start.toInt())
            }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun fullScreen(player: FrameLayout, back: () -> Unit) {
        root.setBackgroundColor(Color.BLACK)
        root.addView(player, LinearLayout.LayoutParams(-1, 0, 1f))
        fullTop = activity.row().apply {
            setPadding(activity.dp(12), activity.dp(6), activity.dp(12), activity.dp(6))
            setBackgroundColor(0xbb080c14.toInt())
            addView(activity.backButton(Palette.blue, "Tam ekrandan çık", back),
                LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
            addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(displaySelector, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = activity.dp(8) })
            addView(language, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = activity.dp(8) })
            addView(activity.press("Altyazı ayarları") { editAppearance() }, LinearLayout.LayoutParams(-2, -2))
        }.also { player.addView(it, FrameLayout.LayoutParams(-1, -2, Gravity.TOP)) }
        fullBottom = transport().apply {
            setPadding(activity.dp(12), activity.dp(6), activity.dp(12), activity.dp(6))
            setBackgroundColor(0xbb080c14.toInt())
        }.also {
            player.addView(it, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            it.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionSubtitle() }
        }
        setFullControls(true)
    }

    private fun transport() = activity.row().apply {
        addView(playback, LinearLayout.LayoutParams(-2, -2))
        addView(seek, LinearLayout.LayoutParams(0, activity.dp(48), 1f))
        addView(timer, LinearLayout.LayoutParams(-2, -2))
    }

    private fun connectPlayer() {
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
                handler.removeCallbacks(hideControls)
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                if (prepared) seekTo(bar.progress)
                scheduleControls()
            }
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser && prepared) timer.text = "${clipTime(value.toLong())} / ${clipTime(video.duration.toLong())}"
            }
        })
        playback.isEnabled = false
        seek.isEnabled = false
        video.setOnPreparedListener { media ->
            if (!open) return@setOnPreparedListener
            prepared = true
            playback.isEnabled = true
            seek.isEnabled = true
            seek.max = video.duration.coerceAtLeast(1)
            media.setOnSeekCompleteListener {
                if (open) {
                    requestedPosition = null
                    updatePlayback()
                }
            }
            seekTo(playbackPosition().coerceAtLeast(1))
            startIfReady()
        }
        video.setOnCompletionListener {
            wantsPlayback = false
            requestedPosition = null
            setFullControls(true)
            updatePlayback()
        }
        video.setOnErrorListener { _, _, _ ->
            playbackError = true
            wantsPlayback = false
            playback.isEnabled = false
            seek.isEnabled = false
            details.text = "Bu klip telefonda oynatılamadı."
            details.visibility = View.VISIBLE
            if (initial.fullScreen) {
                subtitle.text = details.text
                subtitle.visibility = View.VISIBLE
                setFullControls(true)
            }
            true
        }
        video.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (open) {
                positionSubtitle()
                updateLens(playbackPosition().toLong())
            }
        }
        video.setVideoURI(capture.uri)
    }

    fun update(state: ClipStatus, result: ClipTranscript?) {
        if (showing != state) {
            if (showing?.revision != state.revision) {
                setCues(emptyList())
                if (!playbackError) details.text = ""
            }
            showing = state
            status.text = state.label(false)
            bar.visibility = if (state.working) View.VISIBLE else View.GONE
            bar.progress = state.progress
            retry.visibility = if (state.stage == ClipStage.IDLE || state.stage == ClipStage.FAILED) View.VISIBLE else View.GONE
            retry.text = if (state.stage == ClipStage.FAILED) "Yeniden dene" else "Türkçeye çevir"
        }
        if (result != null) {
            if (cues != result.cues) {
                if (state.stage == ClipStage.FAILED && result.cues.isNotEmpty()) mode = Language.SOURCE
                setCues(result.cues)
                languageText()
            }
            if (!playbackError) {
                details.text = when {
                    result.audioFailed -> "Ses okunamadı. Ekran yazıları kullanılabilir."
                    result.screenFailed -> "Ekran yazıları okunamadı. Konuşmalar kullanılabilir."
                    state.stage == ClipStage.EMPTY -> "Videoda çevrilebilir konuşma veya ekran yazısı algılanmadı."
                    state.stage == ClipStage.FAILED -> "Algılanan metinleri orijinal dilde okuyabilirsin."
                    else -> ""
                }
            }
        }
        details.visibility = if (details.text.isNotEmpty()) View.VISIBLE else View.GONE
        language.visibility = if (cues.isNotEmpty()) View.VISIBLE else View.GONE
        updatePlayback()
    }

    private fun setCues(next: List<ClipText>) {
        cues = next
        translatedCues = next.filter { !it.turkish.isNullOrBlank() }
        opticalCues = translatedCues.filter { it.origin != ClipOrigin.AUDIO && it.anchors.isNotEmpty() }
        rows.notifyDataSetChanged()
    }

    private fun selectAreas() {
        if (areaDialog?.isShowing == true) return
        val position = playbackPosition().toLong()
        wantsPlayback = false
        video.pause()
        updatePlayback()
        areaDialog = CaptureClipRegionEditor(activity, capture, position).show()
    }

    private fun editAppearance() {
        if (appearanceDialog?.isShowing == true) return
        handler.removeCallbacks(hideControls)
        appearanceDialog = activity.showClipAppearance(appearance, subtitle.text.toString(),
            changed = { updated ->
                appearance = updated
                appearance.style(subtitle)
                positionSubtitle()
            },
            move = {
                placingSubtitle = true
                wantsPlayback = false
                video.pause()
                handler.removeCallbacks(hideControls)
                updatePlayback()
            },
        ).also { it.setOnDismissListener { scheduleControls() } }
    }

    private fun languageText() {
        language.text = "${mode.label} ▾"
        language.contentDescription = "Altyazı dili. ${mode.label}"
    }

    private fun chooseLanguage() {
        handler.removeCallbacks(hideControls)
        PopupMenu(activity, language).apply {
            Language.entries.forEachIndexed { index, choice ->
                menu.add(0, index, index, choice.label).apply {
                    isCheckable = true
                    isChecked = choice == mode
                }
            }
            setOnMenuItemClickListener {
                mode = Language.entries[it.itemId]
                languageText()
                rows.notifyDataSetChanged()
                updatePlayback()
                true
            }
            setOnDismissListener { scheduleControls() }
            show()
        }
    }

    private fun displayText() {
        displaySelector.text = "${displayMode.label} ▾"
        displaySelector.contentDescription = "Çeviri gösterimi. ${displayMode.label}"
    }

    private fun chooseDisplayMode() {
        handler.removeCallbacks(hideControls)
        PopupMenu(activity, displaySelector).apply {
            ClipDisplayMode.entries.forEachIndexed { index, choice ->
                menu.add(0, index, index, choice.label).apply {
                    isCheckable = true
                    isChecked = choice == displayMode
                }
            }
            setOnMenuItemClickListener {
                displayMode = ClipDisplayMode.entries[it.itemId]
                displayMode.save(activity)
                placingSubtitle = false
                displayText()
                updatePlayback()
                true
            }
            setOnDismissListener { scheduleControls() }
            show()
        }
    }

    private fun setFullControls(visible: Boolean) {
        if (!initial.fullScreen) return
        fullControls = visible
        fullTop?.visibility = if (visible) View.VISIBLE else View.GONE
        fullBottom?.visibility = if (visible) View.VISIBLE else View.GONE
        positionSubtitle()
    }

    private fun positionSubtitle() {
        val bounds = subtitleBounds() ?: return
        val width = bounds.width()
        if (subtitle.maxWidth != width) subtitle.maxWidth = width
        val selected = movedSubtitle ?: appearance.position
        subtitle.translationX = bounds.left + (width - subtitle.width).coerceAtLeast(0) * selected.x
        subtitle.translationY = bounds.top + (bounds.height() - subtitle.height).coerceAtLeast(0) * selected.y
    }

    private fun subtitleBounds(): Rect? {
        if (video.width <= 0 || video.height <= 0) return null
        val padding = activity.dp(8)
        val bounds = Rect(video.left + padding, video.top + padding, video.right - padding, video.bottom - padding)
        if (initial.fullScreen && fullControls) {
            val bottom = fullBottom?.top?.takeIf { it > 0 }
            val top = fullTop?.bottom?.takeIf { it > 0 }
            if (bottom != null) bounds.bottom = minOf(bounds.bottom, bottom - padding)
            if (top != null) bounds.top = maxOf(bounds.top, top + padding)
        }
        return bounds.takeUnless { it.isEmpty }
    }

    private data class SubtitleDrag(
        val x: Float, val y: Float, val position: ClipSubtitlePosition, val text: String,
    )

    private fun moveSubtitle(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (subtitleBounds() == null) return false
                subtitleDrag = SubtitleDrag(event.rawX, event.rawY, appearance.position, subtitle.text.toString())
                handler.removeCallbacks(hideControls)
                subtitle.parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val drag = subtitleDrag ?: return false
                val bounds = subtitleBounds() ?: return true
                val dx = event.rawX - drag.x
                val dy = event.rawY - drag.y
                if (movedSubtitle != null || kotlin.math.abs(dx) >= touchSlop || kotlin.math.abs(dy) >= touchSlop) {
                    movedSubtitle = drag.position.moved(dx, dy, (bounds.width() - subtitle.width).toFloat(),
                        (bounds.height() - subtitle.height).toFloat())
                    positionSubtitle()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val moved = movedSubtitle
                movedSubtitle = null
                subtitleDrag = null
                subtitle.parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (moved == null) subtitle.performClick()
                    else {
                        appearance = appearance.copy(position = moved)
                        appearance.save(activity)
                        placingSubtitle = false
                    }
                }
                positionSubtitle()
                updatePlayback()
                scheduleControls()
            }
            else -> return subtitleDrag != null
        }
        return true
    }

    private fun scheduleControls() {
        handler.removeCallbacks(hideControls)
        if (initial.fullScreen && fullControls && video.isPlaying) handler.postDelayed(hideControls, 3400L)
    }

    private fun togglePlayback() {
        if (!prepared) return
        placingSubtitle = false
        wantsPlayback = !video.isPlaying
        if (wantsPlayback) startIfReady()
        else {
            video.pause()
            setFullControls(true)
            updatePlayback()
        }
    }

    private fun startIfReady() {
        if (foreground && prepared && wantsPlayback) {
            video.start()
            scheduleControls()
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    private fun updatePlayback() {
        val position = playbackPosition()
        val duration = if (prepared) video.duration else capture.durationMs.toInt()
        if (!dragging) {
            timer.text = "${clipTime(position.toLong())} / ${clipTime(duration.toLong())}"
            seek.progress = position
        }
        playback.text = if (video.isPlaying) "Duraklat" else "Oynat"
        val active = ClipTimeline.captionAt(visibleCues(), position.toLong())
        val text = when {
            subtitleDrag != null -> subtitleDrag?.text.orEmpty()
            placingSubtitle -> "Altyazıyı istediğin yere sürükle"
            playbackError && initial.fullScreen -> details.text.toString()
            !displayMode.subtitles || active == null -> ""
            else -> textFor(active)
        }
        if (subtitle.text.toString() != text) subtitle.text = text
        val visibility = if (text.isNotBlank()) View.VISIBLE else View.GONE
        if (subtitle.visibility != visibility) subtitle.visibility = visibility
        if (visibility == View.VISIBLE) positionSubtitle()
        updateLens(position.toLong())
    }

    private fun updateLens(position: Long) {
        val width = video.width
        val height = video.height
        if (width <= 0 || height <= 0) return
        val lines = if (!displayMode.lens || mode == Language.SOURCE || playbackError) emptyList() else opticalCues.asSequence()
            .filter { displayMode.drawsLens(it.origin) && position >= it.start && position < it.end }
            .mapNotNull { cue ->
                val placement = ClipGeometry.at(cue.anchors, position) ?: return@mapNotNull null
                val box = placement.box
                val rect = Rect((box.left * width).roundToInt(), (box.top * height).roundToInt(),
                    (box.right * width).roundToInt(), (box.bottom * height).roundToInt())
                if (rect.isEmpty) null else FocusText(rect, cue.original, cue.turkish, placement.background)
            }.toList()
        if (lensWidth != width || lensHeight != height || lensLines != lines) {
            lensWidth = width
            lensHeight = height
            lensLines = lines
            // The same renderer as Görsel Çeviri draws onto a transparent, fitted video frame.
            lens.show(width, height, null, lines)
        }
    }

    private fun seekTo(position: Int) {
        val target = position.coerceIn(0, video.duration.coerceAtLeast(0))
        requestedPosition = target
        video.seekTo(target)
        updatePlayback()
    }

    private fun playbackPosition(): Int = requestedPosition ?: if (prepared) video.currentPosition else initial.position

    private fun visibleCues(): List<ClipText> =
        if (mode == Language.SOURCE || mode == Language.BOTH) cues else translatedCues

    private fun textFor(cue: ClipText): String = when (mode) {
        Language.SOURCE -> cue.original
        Language.BOTH -> if (cue.turkish == null) cue.original else "${cue.turkish}\n${cue.original}"
        Language.TURKISH -> cue.turkish.orEmpty()
    }

    fun snapshot() = ClipPlaybackState(initial.fullScreen, playbackPosition(), wantsPlayback, mode.ordinal)

    fun resume() {
        foreground = true
        startIfReady()
    }

    fun pause() {
        foreground = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(hideControls)
        video.pause()
        updatePlayback()
    }

    override fun close() {
        open = false
        areaDialog?.dismiss()
        appearanceDialog?.dismiss()
        handler.removeCallbacksAndMessages(null)
        video.stopPlayback()
    }

    private inner class CueRows : BaseAdapter() {
        override fun getCount(): Int = visibleCues().size
        override fun getItem(position: Int): ClipText = visibleCues()[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val cell = recycled as? LinearLayout ?: activity.stack().apply {
                setPadding(activity.dp(13), activity.dp(8), activity.dp(13), activity.dp(9))
                addView(activity.copy("", 12, Palette.mint, true))
                addBelow(activity.copy("", 15, Palette.white), 2)
            }
            val cue = getItem(position)
            cell.background = activity.filled(if (position % 2 == 0) 0xff1c2840.toInt() else 0xff192039.toInt(), 10)
            (cell.getChildAt(0) as TextView).apply {
                val source = when (cue.origin) {
                    ClipOrigin.AUDIO -> "Klip sesi"
                    ClipOrigin.SUBTITLE -> "Ekrandaki altyazı"
                    ClipOrigin.SCREEN -> "Ekran yazısı"
                }
                text = "${clipTime(cue.start)}   ·   $source"
                setTextColor(if (cue.origin == ClipOrigin.SCREEN) Palette.peach else Palette.mint)
            }
            (cell.getChildAt(1) as TextView).text = textFor(cue)
            return cell
        }
    }
}

internal fun clipTime(milliseconds: Long): String {
    val seconds = (milliseconds / 1000L).coerceAtLeast(0)
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
