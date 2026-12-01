// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import com.draborneagle.draborntranslate.GamePacksActivity
import com.draborneagle.draborntranslate.GameReadingProfile
import com.draborneagle.draborntranslate.GameTranslatorEngine
import com.draborneagle.draborntranslate.ImportedGamePack
import com.draborneagle.draborntranslate.Miami
import com.draborneagle.draborntranslate.Palette
import com.draborneagle.draborntranslate.R
import com.draborneagle.draborntranslate.actionRow
import com.draborneagle.draborntranslate.addBelow
import com.draborneagle.draborntranslate.copy
import com.draborneagle.draborntranslate.dp
import com.draborneagle.draborntranslate.filled
import com.draborneagle.draborntranslate.miamiChoice
import com.draborneagle.draborntranslate.pageRoot
import com.draborneagle.draborntranslate.press
import com.draborneagle.draborntranslate.row
import com.draborneagle.draborntranslate.stack
import com.draborneagle.draborntranslate.titleBar
import com.gametranslator.gametranslator_mobile.core.TextBox
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class PortalCameraActivity : ComponentActivity() {
    private val preferences by lazy { getSharedPreferences("portal_camera", MODE_PRIVATE) }
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val translator by lazy { GameTranslatorEngine(this, GameReadingProfile.GTA_6) }
    private val recognizer = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val session by lazy {
        CameraTranslationSession(SystemClock::elapsedRealtime, translator::translateCamera) { frame ->
            output = frame
            showOutput()
        }
    }

    private lateinit var preview: PreviewView
    private lateinit var overlay: CameraOverlay
    private lateinit var mode: CameraMode
    private lateinit var region: TextBox
    private lateinit var status: TextView
    private lateinit var caption: TextView
    private lateinit var original: TextView
    private lateinit var guide: TextView
    private lateinit var cameraButton: Button
    private lateinit var regionButton: Button
    private lateinit var modeButtons: Map<CameraMode, Button>
    private lateinit var packButton: Button
    private var controller: LifecycleCameraController? = null
    private var wanted = false
    private var resumed = false
    private var streaming = false
    private var editing = false
    private var showEnglish = false
    private var failure: String? = null
    private var packReady = false
    private var output = CameraOutput()

    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        wanted = granted
        failure = if (granted) null else "Canlı okuma için kamera izni gerekiyor."
        if (granted && resumed) startCamera()
        showOutput()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = CameraMode.entries.firstOrNull { it.name == preferences.getString("mode", null) } ?: CameraMode.SUBTITLES
        region = savedRegion()
        showEnglish = preferences.getBoolean("showEnglish", false)
        wanted = savedInstanceState?.getBoolean("cameraWanted") ?: hasCameraPermission()
        createScreen()
        session.reset(mode)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("cameraWanted", wanted)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        val installed = ImportedGamePack.hasGta(this)
        if (installed != packReady) session.refreshPack()
        packReady = installed
        if (wanted && hasCameraPermission()) startCamera()
        showOutput()
    }

    override fun onPause() {
        resumed = false
        stopCamera()
        super.onPause()
    }

    override fun onDestroy() {
        if (recognizer.isInitialized()) recognizer.value.close()
        translator.close()
        super.onDestroy()
    }

    private fun startCamera() {
        if (controller != null || !hasCameraPermission()) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)) {
            wanted = false
            failure = "Bu telefonda arka kamera bulunamadı."
            showOutput()
            return
        }
        failure = null
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        translator.prepare {}
        val camera = LifecycleCameraController(this)
        controller = camera
        val detector = recognizer.value
        val analyzer = MlKitAnalyzer(listOf(detector), ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED,
            mainExecutor) { result ->
            if (controller !== camera || !streaming || editing) return@MlKitAnalyzer
            val reading = result.getValue(detector)
            if (reading == null) {
                if (failure == null) {
                    failure = "Yazı okunamadı. Kamerayı yeniden açmayı deneyin."
                    session.reset(mode)
                }
                return@MlKitAnalyzer
            }
            failure = null
            session.read(cameraText(readLines(reading), region, mode))
        }
        try {
            camera.cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            camera.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            camera.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            camera.imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(1280, 720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
            camera.setImageAnalysisAnalyzer(mainExecutor, object : ImageAnalysis.Analyzer {
                private var lastRead = 0L

                override fun analyze(image: ImageProxy) {
                    val now = SystemClock.elapsedRealtime()
                    if (controller !== camera || editing || now - lastRead < SCAN_INTERVAL_MS) {
                        image.close()
                        return
                    }
                    lastRead = now
                    analyzer.analyze(image)
                }

                override fun getTargetCoordinateSystem() = analyzer.targetCoordinateSystem
                override fun updateTransform(matrix: Matrix?) = analyzer.updateTransform(matrix)
            })
            preview.controller = camera
            camera.bindToLifecycle(this)
            val initial = camera.initializationFuture
            initial.addListener({
                if (controller === camera) runCatching {
                    initial.get()
                    camera.cameraInfo?.cameraState?.observe(this) { state ->
                        if (controller === camera) cameraStateChanged(state)
                    }
                }.onFailure(::cameraFailed)
            }, mainExecutor)
        } catch (error: Exception) {
            cameraFailed(error)
        }
        showOutput()
    }

    private fun cameraStateChanged(state: CameraState) {
        val code = state.error?.code ?: return
        failure = when (code) {
            CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> "Kamerayı başka bir uygulama kullanıyor."
            CameraState.ERROR_CAMERA_DISABLED -> "Android’de kamera erişimi kapalı."
            else -> "Kamera bağlantısı kesildi."
        }
        session.reset(mode)
    }

    private fun cameraFailed(error: Throwable) {
        Log.w("PortalCamera", "Kamera başlatılamadı", error)
        wanted = false
        failure = "Kamera başlatılamadı. Tekrar deneyin."
        stopCamera()
    }

    private fun stopCamera() {
        streaming = false
        val previous = controller
        controller = null
        previous?.clearImageAnalysisAnalyzer()
        previous?.cameraInfo?.cameraState?.removeObservers(this)
        preview.controller = null
        previous?.unbind()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (editing) setEditing(false)
        session.reset(mode)
    }

    private fun readLines(reading: Text): List<CameraLine> {
        val width = preview.width.toDouble()
        val height = preview.height.toDouble()
        if (width == 0.0 || height == 0.0) return emptyList()
        return reading.textBlocks.flatMapIndexed { index, block ->
            block.lines.mapNotNull { item ->
                val box = item.boundingBox ?: return@mapNotNull null
                if (box.height() < dp(5)) return@mapNotNull null
                CameraLine(item.text, TextBox(box.left / width, box.top / height,
                    box.right / width, box.bottom / height), index, item.confidence)
            }
        }
    }

    private fun hasCameraPermission() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun toggleCamera() {
        failure = null
        if (controller != null) {
            wanted = false
            stopCamera()
            return
        }
        wanted = true
        if (hasCameraPermission()) {
            startCamera()
            return
        }
        if (preferences.getBoolean("permissionAsked", false) && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            preferences.edit().putBoolean("permissionAsked", true).apply()
            requestCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun createScreen() {
        val header = titleBar("Canlı Kamera Çevirisi", Miami.aqua).apply {
            addView(ImageButton(this@PortalCameraActivity).apply {
                contentDescription = "Kamera ayarları"
                setImageResource(R.drawable.ic_more_vert)
                setColorFilter(Miami.aqua)
                background = RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), filled(Miami.surface, 14, Miami.edge), null)
                setOnClickListener { openMenu(this) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        modeButtons = CameraMode.entries.associateWith { pick -> press(pick.label) { switchMode(pick) } }
        val modes = actionRow(modeButtons.getValue(CameraMode.SUBTITLES), modeButtons.getValue(CameraMode.SCREEN))
        preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        overlay = CameraOverlay(this, ::saveRegion).apply {
            region = this@PortalCameraActivity.region.takeIf { mode == CameraMode.SUBTITLES }
        }
        guide = copy("", 15, Palette.white, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(11), dp(16), dp(11))
            background = filled(0xE60E1425.toInt(), 14)
        }
        val viewer = FrameLayout(this).apply {
            background = filled(Color.BLACK, 16, Miami.edge)
            clipToOutline = true
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(this@PortalCameraActivity.overlay, FrameLayout.LayoutParams(-1, -1))
            addView(guide, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
            })
        }
        cameraButton = press("Kamerayı aç", Miami.aqua, ::toggleCamera)
        regionButton = press("Alan seç", action = { setEditing(!editing) })
        val controls = actionRow(cameraButton, regionButton)
        val panel = createCaptionPanel()
        val body = if (landscape) row().apply {
            gravity = Gravity.TOP
            addView(viewer, LinearLayout.LayoutParams(0, -1, 1f))
            addView(stack().apply {
                setPadding(dp(10), 0, 0, 0)
                addView(modes)
                addBelow(controls, 5)
                addBelow(panel, 7)
            }, LinearLayout.LayoutParams(dp(285), -1))
        } else stack().apply {
            addView(modes)
            addView(viewer, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
            addBelow(controls, 8)
            addBelow(panel, 8)
        }
        pageRoot(stack().apply {
            addView(header)
            body.setPadding(dp(12), 0, dp(12), dp(10))
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }, Miami.aqua, Miami.night)
        preview.previewStreamState.observe(this) { state ->
            val active = state == PreviewView.StreamState.STREAMING && controller != null
            if (streaming && !active) session.reset(mode)
            streaming = active
            showOutput()
        }
        paintModes()
    }

    private fun createCaptionPanel() = stack().apply {
        setPadding(dp(12), dp(9), dp(12), dp(10))
        background = filled(Miami.surface, 16, Miami.edge)
        status = copy("", 12, Miami.aqua, true).apply { maxLines = 2 }
        packButton = press("Paketi ekle") { startActivity(Intent(this@PortalCameraActivity, GamePacksActivity::class.java)) }
        addView(row().apply {
            addView(status, LinearLayout.LayoutParams(0, -2, 1f))
            addView(packButton, LinearLayout.LayoutParams(-2, dp(44)).apply { marginStart = dp(6) })
        })
        caption = copy("", if (landscape) 18 else 21, Palette.white, true).apply {
            maxLines = if (landscape) 4 else 3
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { showFullTranslation() }
        }
        original = copy("", 13).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        addBelow(caption, 4)
        addBelow(original, 4)
    }

    private fun showOutput() {
        val first = output.showing.firstOrNull()
        val nextStatus = failure ?: when {
            editing -> "Okuma alanı seçiliyor"
            controller != null && !streaming -> "Kamera açılıyor…"
            !streaming -> "Kamera duraklatıldı"
            first?.fromPack == true -> "GTA 6 Türkçe altyazı paketi"
            first != null -> "Cihazda Türkçe çeviri"
            output.waiting -> "Çevriliyor…"
            output.failed -> "Güvenilir çeviri bekleniyor"
            mode == CameraMode.SUBTITLES -> "Altyazı aranıyor"
            else -> "Oyun metni aranıyor"
        }
        status.update(nextStatus)
        caption.update(first?.turkish.orEmpty())
        caption.visibility = if (first == null) View.GONE else View.VISIBLE
        original.update(if (showEnglish) first?.text?.source.orEmpty() else "")
        original.visibility = if (showEnglish && first != null) View.VISIBLE else View.GONE
        overlay.translations = if (mode == CameraMode.SCREEN) output.showing else emptyList()
        val guidance = when {
            editing -> "Okumak istediğin alanı sürükleyerek çiz."
            controller == null -> "GTA 6’da İngilizce altyazıları aç. Telefonun arka kamerasını Portal ekranına tut."
            else -> ""
        }
        guide.update(guidance)
        guide.visibility = if (guidance.isEmpty()) View.GONE else View.VISIBLE
        cameraButton.update(if (controller != null) "Duraklat" else "Kamerayı aç")
        regionButton.isEnabled = streaming
        regionButton.update(if (editing) "Bitir" else "Alan seç")
        packButton.visibility = if (packReady) View.GONE else View.VISIBLE
    }

    private fun showFullTranslation() {
        if (output.showing.isEmpty()) return
        val text = output.showing.joinToString("\n\n") {
            if (showEnglish) "${it.turkish}\n${it.text.source}" else it.turkish
        }
        AlertDialog.Builder(this).setTitle(mode.label).setMessage(text).setPositiveButton("Kapat", null).show()
    }

    private fun switchMode(next: CameraMode) {
        if (mode == next) return
        mode = next
        preferences.edit().putString("mode", mode.name).apply()
        region = savedRegion()
        setEditing(false)
        paintModes()
    }

    private fun paintModes() = modeButtons.forEach { (pick, button) -> button.miamiChoice(pick == mode, Miami.aqua) }

    private fun setEditing(value: Boolean) {
        editing = value
        overlay.editing = value
        overlay.region = region.takeIf { value || mode == CameraMode.SUBTITLES }
        session.reset(mode)
    }

    private fun saveRegion(next: TextBox) {
        region = next
        preferences.edit().putString(regionKey(), listOf(next.left, next.top, next.right, next.bottom).joinToString(",")).apply()
        setEditing(false)
    }

    private fun savedRegion(): TextBox {
        val bounds = preferences.getString(regionKey(), null)?.split(',')?.mapNotNull(String::toDoubleOrNull)
        return if (bounds?.size == 4 && bounds.all(Double::isFinite)) {
            cameraRegion(bounds[0], bounds[1], bounds[2], bounds[3]) ?: mode.defaultRegion
        } else mode.defaultRegion
    }

    private fun regionKey() = "${mode.name}.${if (landscape) "landscape" else "portrait"}"

    private fun openMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "İngilizceyi göster").setCheckable(true).setChecked(showEnglish)
            menu.add(0, 2, 0, "Okuma alanını sıfırla")
            menu.add(0, 3, 0, "GTA 6 altyazı paketi")
            menu.add(0, 4, 0, "Kullanım")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        showEnglish = !showEnglish
                        preferences.edit().putBoolean("showEnglish", showEnglish).apply()
                        showOutput()
                    }
                    2 -> {
                        preferences.edit().remove(regionKey()).apply()
                        region = mode.defaultRegion
                        setEditing(false)
                    }
                    3 -> startActivity(Intent(this@PortalCameraActivity, GamePacksActivity::class.java))
                    4 -> AlertDialog.Builder(this@PortalCameraActivity).setTitle("Portal ekranını okut")
                        .setMessage("GTA 6’da İngilizce altyazıları aç. Telefonu Portal’a paralel ve mümkünse yatay tut. " +
                            "Odaklamak için ekrana dokun, yakınlaştırmak için iki parmağını aç. " +
                            "Alan seç ile kesikli çerçeveyi altyazının üstüne taşı. Görev ve menü yazıları için Ekran metni modunu aç.")
                        .setPositiveButton("Tamam", null).show()
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
            show()
        }
    }

    private fun TextView.update(value: String) {
        if (text != value) text = value
    }

    private companion object { const val SCAN_INTERVAL_MS = 160L }
}
