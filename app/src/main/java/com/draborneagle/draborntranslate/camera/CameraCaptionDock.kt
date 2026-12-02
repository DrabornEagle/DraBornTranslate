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
import com.draborneagle.draborntranslate.filled
import com.draborneagle.draborntranslate.press
import com.draborneagle.draborntranslate.row
import com.draborneagle.draborntranslate.stack
import kotlin.math.roundToInt

internal data class CameraCaption(val turkish: String, val english: String)

internal class CameraCaptionDock(
    context: Context,
    private val landscape: Boolean,
    openTranslation: () -> Unit,
    installPack: () -> Unit,
) : LinearLayout(context) {
    private val status = context.copy("", 12, Miami.aqua, true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val expand = context.press("Tam metin", Miami.lavender, openTranslation)
    private val pack = context.press("Paketi ekle", action = installPack)
    private val caption = context.copy("", if (landscape) 16 else 19, Palette.white, true).apply {
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        setLineSpacing(context.dp(2).toFloat(), 1f)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setOnClickListener { openTranslation() }
    }
    private val original = context.copy("", 13).apply { breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE }
    private val reading = ScrollView(context).apply {
        contentDescription = "Türkçe altyazı okuma alanı"
        isVerticalScrollBarEnabled = true
        addView(context.stack().apply {
            addView(caption)
            addBelow(original, 4)
        })
    }

    init {
        orientation = VERTICAL
        setPadding(context.dp(13), context.dp(4), context.dp(13), context.dp(if (landscape) 4 else 7))
        background = context.filled(Miami.surface, 16, Miami.edge)
        listOf(pack, expand).forEach { button -> button.setPadding(context.dp(10), 0, context.dp(10), 0) }
        val toolbarHeight = context.dp(if (landscape) 27 else 36)
        val toolbar = context.row().apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(status, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(pack, LayoutParams(LayoutParams.WRAP_CONTENT, toolbarHeight).apply { marginStart = context.dp(6) })
            addView(expand, LayoutParams(LayoutParams.WRAP_CONTENT, toolbarHeight).apply { marginStart = context.dp(6) })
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

    fun render(label: String, next: CameraCaption?, showEnglish: Boolean, packReady: Boolean) {
        if (status.text != label) status.text = label
        val text = next?.turkish.orEmpty()
        if (caption.text != text) {
            caption.text = text
            reading.scrollTo(0, 0)
        }
        val english = if (showEnglish) next?.english.orEmpty() else ""
        if (original.text != english) original.text = english
        original.visibility = if (english.isNotEmpty()) VISIBLE else GONE
        reading.visibility = if (next == null) INVISIBLE else VISIBLE
        expand.visibility = if (next == null) GONE else VISIBLE
        pack.visibility = if (packReady) GONE else VISIBLE
    }
}

internal fun cameraCaptionDockHeight(screenDp: Int, landscape: Boolean): Int =
    if (landscape) (screenDp * .22f).roundToInt().coerceIn(64, 76) else 123
