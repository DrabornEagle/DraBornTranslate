// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector

internal enum class CameraAngle(val label: String) {
    NARROW("Dar açı"),
    WIDE("Geniş açı"),
}

internal sealed interface WideCamera {
    data class Zoom(val ratio: Float) : WideCamera
    data class Lens(val selector: CameraSelector) : WideCamera
}

internal fun wideRearLens(cameras: List<CameraInfo>): WideCamera.Lens? =
    cameras.asSequence()
        .filter { it.lensFacing == CameraSelector.LENS_FACING_BACK }
        .map { it to it.intrinsicZoomRatio }
        .filter { (_, ratio) -> ratio > 0f && ratio < 1f }
        .minByOrNull { (_, ratio) -> ratio }
        ?.let { (info, _) -> WideCamera.Lens(info.cameraSelector) }
