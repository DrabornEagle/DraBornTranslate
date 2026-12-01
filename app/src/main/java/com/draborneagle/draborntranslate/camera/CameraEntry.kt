// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.app.Activity
import android.content.Intent
import android.widget.LinearLayout
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.R
import com.draborneagle.draborntranslate.addBelow
import com.draborneagle.draborntranslate.navTile

internal object CameraEntry {
    @JvmStatic
    fun add(activity: Activity, content: LinearLayout) {
        content.addBelow(activity.navTile(
            "Canlı Kamera Çevirisi", "Portal’daki altyazıları ve oyun yazılarını Türkçe oku",
            R.drawable.ic_camera_translate, Palette.mint, 0xFF183944.toInt() to 0xFF281C42.toInt(),
        ) {
            activity.startActivity(Intent(activity, PortalCameraActivity::class.java))
        }, 12)
    }
}
