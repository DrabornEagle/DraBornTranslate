// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import com.draborneagle.draborntranslate.Miami
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.R
import com.draborneagle.draborntranslate.dp
import com.draborneagle.draborntranslate.mix
import com.draborneagle.draborntranslate.pageRoot
import com.draborneagle.draborntranslate.press

internal fun Activity.cameraPage(content: View) {
    pageRoot(FrameLayout(this).apply {
        addView(ImageView(context).apply {
            setImageResource(R.drawable.connection_cover)
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            foreground = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xBC1A0C20.toInt(), 0x1E090913, 0x280D0712, 0xEE150A1B.toInt()))
        }, FrameLayout.LayoutParams(-1, -1))
        addView(content, FrameLayout.LayoutParams(-1, -1))
    }, Miami.pink, 0xFF170F21.toInt())
}

internal fun Context.cameraGlass(accent: Int, radius: Int = 16) =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xF329182E.toInt(), 0xF0121D29.toInt())).apply {
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), mix(Miami.edge, accent, .36f))
    }

internal fun Context.cameraAction(label: String, accent: Int, inset: Int = 0, action: () -> Unit) =
    press(label, action = action).apply {
        setPadding(dp(12), 0, dp(12), 0)
        includeFontPadding = false
        cameraChoice(false, accent, inset)
    }

internal fun Button.cameraChoice(selected: Boolean, accent: Int, inset: Int = 0) {
    val start = paddingStart
    val top = paddingTop
    val end = paddingEnd
    val bottom = paddingBottom
    isSelected = selected
    background = context.cameraButtonSurface(accent, selected, inset)
    setPaddingRelative(start, top, end, bottom)
    setTextColor(ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(Palette.quiet, if (selected) Miami.night else accent),
    ))
}

internal fun Context.cameraIcon(icon: Int, label: String, accent: Int, inset: Int, action: (View) -> Unit) =
    ImageButton(this).apply {
        contentDescription = label
        tooltipText = label
        setImageResource(icon)
        setColorFilter(accent)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = cameraButtonSurface(accent, false, inset)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        setOnClickListener { action(it) }
    }

private fun Context.cameraButtonSurface(accent: Int, selected: Boolean, inset: Int): InsetDrawable {
    val face = if (selected) {
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(accent, mix(accent, Miami.lavender, .40f))).apply {
            cornerRadius = dp(14).toFloat()
        }
    } else cameraGlass(accent, 14)
    val surface = RippleDrawable(ColorStateList.valueOf(0x36FFFFFF), face, null)
    return InsetDrawable(surface, 0, dp(inset), 0, dp(inset))
}
