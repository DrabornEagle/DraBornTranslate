// Signatures for linking against the already compiled APK. Excluded from the output DEX.
package com.draborneagle.draborntranslate

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

internal const val VISUAL_TRANSLATION = "Görsel Çeviri"
internal fun Context.stack(): LinearLayout = error("Compile-time stub")
internal fun Context.row(): LinearLayout = error("Compile-time stub")
internal fun Context.filled(color: Int, radius: Int = 18, outline: Int? = null): GradientDrawable = error("Compile-time stub")
internal fun Context.blend(top: Int, bottom: Int, radius: Int = 22): GradientDrawable = error("Compile-time stub")
internal fun Context.copy(label: CharSequence, size: Int = 15, color: Int = Palette.quiet, bold: Boolean = false): TextView =
    error("Compile-time stub")
internal fun Context.glyph(resource: Int, tint: Int): ImageView = error("Compile-time stub")
internal fun LinearLayout.addBelow(view: View, gap: Int = 0) { error("Compile-time stub") }
internal fun Context.press(label: String, accent: Int? = null, action: () -> Unit): Button = error("Compile-time stub")
internal fun Activity.pageRoot(view: View, accent: Int = Palette.blue, base: Int = Palette.background) { error("Compile-time stub") }
internal fun Context.backButton(accent: Int, label: String = "Geri", action: () -> Unit): ImageButton = error("Compile-time stub")
internal fun Activity.titleBar(title: String, accent: Int = Palette.blue): LinearLayout = error("Compile-time stub")
