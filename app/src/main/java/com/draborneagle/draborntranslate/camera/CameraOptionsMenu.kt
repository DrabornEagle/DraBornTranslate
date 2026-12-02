// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import com.draborneagle.draborntranslate.Miami
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.addBelow
import com.draborneagle.draborntranslate.blend
import com.draborneagle.draborntranslate.copy
import com.draborneagle.draborntranslate.dp
import com.draborneagle.draborntranslate.filled
import com.draborneagle.draborntranslate.glyph
import com.draborneagle.draborntranslate.mix
import com.draborneagle.draborntranslate.row
import com.draborneagle.draborntranslate.stack

internal data class CameraMenuOption(
    val label: String,
    val icon: Int,
    val accent: Int,
    val checked: Boolean? = null,
    val enabled: Boolean = true,
    val action: () -> Unit,
)

internal fun Context.showCameraOptions(anchor: View, options: List<CameraMenuOption>, columns: Int = 1): PopupWindow {
    val gap = dp(7)
    val width = minOf(dp(if (columns == 1) 316 else 354), (anchor.rootView.width - dp(24)).coerceAtLeast(1))
    val popup = PopupWindow(width, -2).apply {
        isFocusable = true
        isOutsideTouchable = true
        elevation = dp(18).toFloat()
        setBackgroundDrawable(blend(0xFF242444.toInt(), 0xFF111B2B.toInt(), 20))
    }
    val panel = stack().apply {
        setPadding(dp(8), dp(8), dp(8), dp(8))
        options.chunked(columns).forEachIndexed { index, group ->
            addBelow(row().apply {
                group.forEachIndexed { column, option ->
                    addView(cameraMenuRow(option) { popup.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (column > 0) marginStart = dp(5)
                    })
                }
            }, if (index == 0) 0 else 5)
        }
    }
    popup.contentView = ScrollView(this).apply {
        addView(panel, FrameLayout.LayoutParams(-1, -2))
    }
    panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    popup.height = minOf(panel.measuredHeight, popup.getMaxAvailableHeight(anchor, gap))
    popup.showAsDropDown(anchor, 0, gap, Gravity.END)
    return popup
}

private fun Context.cameraMenuRow(option: CameraMenuOption, close: () -> Unit) = row().apply {
    minimumHeight = dp(50)
    setPadding(dp(8), dp(6), dp(10), dp(6))
    val surface = mix(Miami.surface, option.accent, if (option.checked == true) .21f else .08f)
    background = RippleDrawable(ColorStateList.valueOf(0x36FFFFFF),
        filled(surface, 14, mix(Miami.edge, option.accent, .23f)), null)
    isEnabled = option.enabled
    isFocusable = option.enabled
    alpha = if (option.enabled) 1f else .48f
    contentDescription = option.label
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = if (option.checked == null) Button::class.java.name else CheckBox::class.java.name
            info.isCheckable = option.checked != null
            info.isChecked = option.checked == true
        }
    }
    addView(FrameLayout(context).apply {
        background = filled(mix(Miami.surface, option.accent, .25f), 10)
        addView(glyph(option.icon, option.accent), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
    }, LinearLayout.LayoutParams(dp(34), dp(34)))
    addView(copy(option.label, 14, Palette.white, true).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
    option.checked?.let { selected ->
        addView(CheckBox(context).apply {
            isChecked = selected
            buttonTintList = ColorStateList.valueOf(if (selected) option.accent else Palette.quiet)
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(30), dp(34)))
    }
    setOnClickListener {
        close()
        option.action()
    }
}
