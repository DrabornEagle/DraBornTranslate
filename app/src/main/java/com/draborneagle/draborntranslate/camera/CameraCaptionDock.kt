// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.content.Context
import android.graphics.text.LineBreaker
import android.text.TextUtils
import android.widget.LinearLayout
import android.widget.ScrollView
import com.draborneagle.draborntranslate.Miami
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.addBelow
import com.draborneagle.draborntranslate.copy
import com.draborneagle.draborntranslate.dp
import com.draborneagle.draborntranslate.row
import com.draborneagle.draborntranslate.stack
import kotlin.math.roundToInt

internal data class CameraCaption(val turkish: String, val english: String)

internal class CameraCaptionDock(
    context: Context,
    private val landscape: Boolean,
    private val colors: CameraCaptionColors = CameraCaptionColors(),
    openTranslation: () -> Unit,
    stopScene: (() -> Unit)? = null,
    installPack: () -> Unit,
) : LinearLayout(context) {
    private val status = context.copy("", 12, Miami.pink, true).apply {
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val expand = context.cameraAction("Tam metin", Miami.lavender, action = openTranslation)
    private val pack = context.cameraAction("Paketi ekle", Miami.aqua, action = installPack)
    private val stop = stopScene?.let { context.cameraAction("Takibi durdur", Miami.coral, action = it) }
    private val caption = context.copy("", if (landscape) 16 else 19, Palette.white, true).apply {
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        setLineSpacing(context.dp(2).toFloat(), 1f)
        includeFontPadding = false
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setOnClickListener { openTranslation() }
    }
    private val original = context.copy("", 13).apply {
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        includeFontPadding = false
    }
    private val reading = ScrollView(context).apply {
        contentDescription = "Türkçe altyazı okuma alanı"
        isVerticalScrollBarEnabled = true
        addView(context.stack().apply {
            addView(caption)
            addBelow(original, 4)
        })
    }
    private var styledSpeakers = true

    init {
        orientation = VERTICAL
        setPadding(context.dp(13), context.dp(4), context.dp(13), context.dp(if (landscape) 4 else 7))
        background = context.cameraGlass(Miami.pink)
        val actions = listOfNotNull(pack, stop, expand)
        actions.forEach { button -> button.setPadding(context.dp(8), 0, context.dp(8), 0) }
        val toolbarHeight = context.dp(if (landscape) 24 else 36)
        if (landscape) actions.forEach { it.textSize = 12f }
        val toolbar = context.row().apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(status, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            actions.forEach { button ->
                addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, toolbarHeight).apply { marginStart = context.dp(6) })
            }
        }
        addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, toolbarHeight))
        addView(reading, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = context.dp(if (landscape) 1 else 3)
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (landscape && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) {
            MeasureSpec.makeMeasureSpec(minOf(context.dp(560), MeasureSpec.getSize(widthMeasureSpec)), MeasureSpec.EXACTLY)
        } else widthMeasureSpec
        super.onMeasure(width, heightMeasureSpec)
    }

    fun render(
        label: String,
        next: CameraCaption?,
        showEnglish: Boolean,
        packReady: Boolean,
        colorSpeakers: Boolean = true,
        followingScene: Boolean = false,
    ) {
        if (status.text != label) status.text = label
        val text = next?.turkish.orEmpty()
        val textChanged = caption.text.toString() != text
        val styleChanged = styledSpeakers != colorSpeakers
        if (textChanged || styleChanged) {
            caption.text = if (colorSpeakers) colors.style(text) else text
            if (textChanged) reading.scrollTo(0, 0)
        }
        val english = if (showEnglish) next?.english.orEmpty() else ""
        if (original.text.toString() != english || styleChanged) {
            original.text = if (colorSpeakers) colors.style(english) else english
        }
        styledSpeakers = colorSpeakers
        original.visibility = if (english.isNotEmpty()) VISIBLE else GONE
        reading.visibility = if (next == null) INVISIBLE else VISIBLE
        expand.visibility = if (next == null) GONE else VISIBLE
        pack.visibility = if (packReady || followingScene) GONE else VISIBLE
        stop?.visibility = if (followingScene) VISIBLE else GONE
    }
}

internal fun cameraCaptionDockHeight(screenDp: Int, landscape: Boolean): Int =
    if (landscape) (screenDp * .20f).roundToInt().coerceIn(62, 70) else 123
