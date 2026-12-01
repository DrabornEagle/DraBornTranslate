// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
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
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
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
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class PortalCameraActivity : ComponentActivity() {
    private val preferences by lazy { getSharedPreferences("portal_camera", MODE_PRIVATE) }
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val translator by lazy { GameTranslatorEngine(this, GameReadingProfile.GTA_6) }
    private val recognizer = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val cameraWorker = Executors.newSingleThreadExecutor()
    private val session by lazy {
        CameraTranslationSession(SystemClock::elapsedRealtime, translator::translateCamera) { frame ->
            output = frame
            showOutput()
        }
    }

    private lateinit var preview: PreviewView
    private lateinit var overlay: CameraOverlay
    private lateinit var mode: CameraMode
    private var region: TextBox? = null
    private lateinit var readingRegion: TextBox
    private lateinit var captionDock: CameraCaptionDock
    private lateinit var guide: TextView
    private lateinit var cameraButton: Button
    private lateinit var regionButton: Button
    private lateinit var focusButton: Button
    private lateinit var modeButtons: Map<CameraMode, Button>
    private var controller: LifecycleCameraController? = null
    private var frameAnalyzer: CameraFrameAnalyzer? = null
    private var wanted = false
    private var resumed = false
    private var streaming = false
    private var editing = false
    private var showEnglish = false
    private var failure: String? = null
    private var packReady = false
    private var output = CameraOutput()
    private var lastSubtitle: CameraCaption? = null
    private var refocus = false
    private var softFrames = 0
    private var lastFocusAt = 0L
    private var focusStatus: String? = null
    private var focusRequest = 0L
    private var focusNotice = 0L

    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        wanted = granted
        failure = if (granted) null else "Canlı okuma için kamera izni gerekiyor."
        if (granted && resumed) startCamera()
        showOutput()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setCameraOrientation(preferences.getInt("orientation", ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR))
        mode = CameraMode.entries.firstOrNull { it.name == preferences.getString("mode", null) } ?: CameraMode.SUBTITLES
        region = savedRegion()
        readingRegion = region ?: mode.defaultRegion
        showEnglish = preferences.getBoolean("showEnglish", false)
        if (mode == CameraMode.SUBTITLES) {
            savedInstanceState?.getString("lastSubtitle")?.let {
                lastSubtitle = CameraCaption(it, savedInstanceState?.getString("lastOriginal").orEmpty())
            }
        }
        wanted = savedInstanceState?.getBoolean("cameraWanted") ?: hasCameraPermission()
        createScreen()
        session.reset(mode)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("cameraWanted", wanted)
        lastSubtitle?.let {
            outState.putString("lastSubtitle", it.turkish)
            outState.putString("lastOriginal", it.english)
        }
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
        cameraWorker.shutdown()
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
        val analyzer = CameraFrameAnalyzer(recognizer.value, mainExecutor) { result ->
            if (controller === camera && streaming && !editing) onFrameReading(result)
        }.also { frameAnalyzer = it }
        try {
            camera.cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            camera.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            camera.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            camera.imageAnalysisOutputImageFormat = ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888
            camera.imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
            camera.setImageAnalysisAnalyzer(cameraWorker, analyzer)
            preview.controller = camera
            camera.bindToLifecycle(this)
            camera.tapToFocusState.observe(this) { state ->
                if (controller === camera && streaming) onTapFocusState(state)
            }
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
        frameAnalyzer?.request = null
        frameAnalyzer = null
        refocus = false
        lastFocusAt = 0L
        softFrames = 0
        focusRequest++
        focusNotice++
        focusStatus = null
        overlay.focus = null
        previous?.clearImageAnalysisAnalyzer()
        previous?.cameraInfo?.cameraState?.removeObservers(this)
        previous?.tapToFocusState?.removeObservers(this)
        preview.controller = null
        previous?.unbind()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (editing) setEditing(false)
        session.reset(mode)
    }

    private fun updateFrameRequest() {
        val analyzer = frameAnalyzer ?: return
        val next = if (streaming && !editing && preview.width > 0 && preview.height > 0) {
            CameraFrameRequest(preview.width, preview.height, mode, region)
        } else null
        if (analyzer.request != next) analyzer.request = next
    }

    private fun onFrameReading(frame: CameraFrameReading?) {
        if (frame == null) {
            if (failure == null) {
                failure = "Yazı okunamadı. Kamerayı yeniden açmayı deneyin."
                session.reset(mode)
            }
            return
        }
        failure = null
        readingRegion = frame.region
        overlay.region = readingRegion.takeIf { mode == CameraMode.SUBTITLES }
        if (refocus) {
            refocus = false
            if (focusReadingArea(showFeedback = false)) return
        }
        softFrames = if (frame.softEdges && frame.text.isEmpty()) minOf(softFrames + 1, 3) else 0
        if (softFrames >= 3 && SystemClock.elapsedRealtime() - lastFocusAt >= 3500L) {
            // Retry on a slightly wider point just above the text, on the same display plane.
            focusReadingArea(showFeedback = false, retry = true)
            softFrames = 0
        }
        session.read(frame.text)
    }

    private fun setCameraOrientation(value: Int) {
        if (requestedOrientation != value) requestedOrientation = value
    }

    private fun changeOrientation(value: Int) {
        preferences.edit().putInt("orientation", value).apply()
        setCameraOrientation(value)
    }

    private fun focusReadingArea(showFeedback: Boolean, retry: Boolean = false): Boolean {
        val camera = controller ?: return false
        val info = camera.cameraInfo ?: return false
        val control = camera.cameraControl ?: return false
        if (showFeedback) refocus = false
        val x = (readingRegion.centerX * preview.width).toFloat()
        val center = (readingRegion.centerY * preview.height).toFloat()
        val y = if (retry) center - (readingRegion.height * preview.height * .25).toFloat() else center
        val factory = preview.meteringPointFactory
        val focusPoint = factory.createPoint(x, y, if (retry) .29f else .21f)
        val exposurePoint = factory.createPoint(x, center, .26f)
        val focus = FocusMeteringAction.Builder(focusPoint, FocusMeteringAction.FLAG_AF)
            .addPoint(exposurePoint, FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(2600, TimeUnit.MILLISECONDS).build()
        lastFocusAt = SystemClock.elapsedRealtime()
        if (!info.isFocusMeteringSupported(focus)) {
            if (showFeedback) announceFocus("Bu kamerada bölgeye odaklama desteklenmiyor.")
            return false
        }
        val id = ++focusRequest
        frameAnalyzer?.ocrAfter = lastFocusAt + 680L
        if (showFeedback) announceFocus("Odaklanıyor…", CameraFocusMark(x, y, Miami.lavender), 4500)
        val action = control.startFocusAndMetering(focus)
        action.addListener({
            if (controller !== camera || id != focusRequest) return@addListener
            val locked = runCatching { action.get().isFocusSuccessful }.getOrDefault(false)
            if (locked) frameAnalyzer?.ocrAfter = maxOf(lastFocusAt + 230L, SystemClock.elapsedRealtime() + 90L)
            if (showFeedback) {
                val mark = CameraFocusMark(x, y, if (locked) Miami.aqua else Miami.coral)
                announceFocus(if (locked) "Odaklandı" else "Netlenmedi. Portal ekranına dokun.", mark)
            }
        }, mainExecutor)
        return true
    }

    private fun onTapFocusState(state: Int) {
        when (state) {
            CameraController.TAP_TO_FOCUS_STARTED -> {
                focusRequest++
                refocus = false
                lastFocusAt = SystemClock.elapsedRealtime()
                frameAnalyzer?.ocrAfter = lastFocusAt + 680L
                announceFocus("Odaklanıyor…", ms = 4500)
            }
            CameraController.TAP_TO_FOCUS_FOCUSED -> {
                frameAnalyzer?.ocrAfter = maxOf(lastFocusAt + 230L, SystemClock.elapsedRealtime() + 90L)
                announceFocus("Odaklandı")
            }
            CameraController.TAP_TO_FOCUS_NOT_FOCUSED, CameraController.TAP_TO_FOCUS_FAILED ->
                announceFocus("Netlenmedi. Altyazıya veya ekran kenarına dokun.")
        }
    }

    private fun announceFocus(message: String, mark: CameraFocusMark? = null, ms: Long = 2400) {
        val id = ++focusNotice
        focusStatus = message
        overlay.focus = mark
        showOutput()
        preview.postDelayed({
            if (focusNotice == id) {
                focusStatus = null
                overlay.focus = null
                showOutput()
            }
        }, ms)
    }

    private fun applyExposure() {
        val camera = controller ?: return
        val exposure = camera.cameraInfo?.exposureState ?: return
        val step = exposure.exposureCompensationStep.toFloat()
        if (!exposure.isExposureCompensationSupported || step <= 0f) return
        val ev = EXPOSURE_VALUES[exposureChoice()]
        val range = exposure.exposureCompensationRange
        val index = (ev / step).roundToInt().coerceIn(range.lower, range.upper)
        if (exposure.exposureCompensationIndex != index) camera.cameraControl?.setExposureCompensationIndex(index)
    }

    private fun exposureChoice() = preferences.getInt("exposure", 1).coerceIn(EXPOSURE_VALUES.indices)

    private fun showExposureOptions() {
        AlertDialog.Builder(this).setTitle("Kamera parlaklığı").setSingleChoiceItems(
            arrayOf("Daha koyu", "Ekran için", "Normal"), exposureChoice(),
        ) { dialog, choice ->
            preferences.edit().putInt("exposure", choice).apply()
            applyExposure()
            dialog.dismiss()
        }.setNegativeButton("Kapat", null).show()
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
            addView(press(if (landscape) "Dikey" else "Yatay", Miami.lavender) {
                changeOrientation(if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
            }, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(6) })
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
            scaleType = PreviewView.ScaleType.FIT_CENTER
            isClickable = true
            contentDescription = "Odaklamak için kamera görüntüsüne dokun"
        }
        overlay = CameraOverlay(this, ::saveRegion).apply {
            region = readingRegion.takeIf { mode == CameraMode.SUBTITLES }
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
        focusButton = press("Odakla", Miami.lavender) { focusReadingArea(showFeedback = true) }
        val brightness = press("Parlaklık") { showExposureOptions() }
        val controls = actionRow(cameraButton, regionButton)
        val cameraControls = actionRow(focusButton, brightness)
        captionDock = CameraCaptionDock(this, landscape, ::showFullTranslation) {
            startActivity(Intent(this, GamePacksActivity::class.java))
        }
        val body = stack().apply {
            if (landscape) {
                val buttons = listOf(modes, controls, cameraControls)
                buttons.forEach { strip ->
                    for (index in 0 until strip.childCount) {
                        val button = strip.getChildAt(index)
                        button.layoutParams.height = dp(44)
                        button.setPadding(dp(4), 0, dp(4), 0)
                    }
                }
                val toolsWidth = (resources.configuration.screenWidthDp * .30f).roundToInt().coerceIn(198, 250)
                addView(row().apply {
                    gravity = Gravity.TOP
                    addView(viewer, LinearLayout.LayoutParams(0, -1, 1f))
                    addView(ScrollView(this@PortalCameraActivity).apply {
                        isVerticalScrollBarEnabled = false
                        addView(stack().apply {
                            addView(modes)
                            addBelow(controls, 5)
                            addBelow(cameraControls, 5)
                        })
                    }, LinearLayout.LayoutParams(dp(toolsWidth), -1).apply { marginStart = dp(8) })
                }, LinearLayout.LayoutParams(-1, 0, 1f))
            } else {
                addView(modes)
                addView(viewer, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
                addBelow(controls, 8)
                addBelow(cameraControls, 5)
            }
            val dockHeight = cameraCaptionDockHeight(resources.configuration.screenHeightDp, landscape)
            addView(captionDock, LinearLayout.LayoutParams(-1, dp(dockHeight)).apply { topMargin = dp(8) })
        }
        pageRoot(stack().apply {
            addView(header)
            body.setPadding(dp(12), 0, dp(12), dp(10))
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }, Miami.aqua, Miami.night)
        preview.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateFrameRequest() }
        preview.previewStreamState.observe(this) { state ->
            val active = state == PreviewView.StreamState.STREAMING && controller != null
            val wasStreaming = streaming
            streaming = active
            updateFrameRequest()
            if (active && !wasStreaming) {
                refocus = true
                applyExposure()
            } else if (wasStreaming && !active) session.reset(mode)
            showOutput()
        }
        paintModes()
    }

    private fun showOutput() {
        val first = output.showing.firstOrNull()
        val current = first?.let { CameraCaption(it.turkish, it.text.source) }
        if (mode == CameraMode.SUBTITLES && current != null) lastSubtitle = current
        val shown = current ?: lastSubtitle
        val nextStatus = failure ?: focusStatus ?: when {
            editing -> "Okuma alanı seçiliyor"
            controller != null && !streaming -> "Kamera açılıyor…"
            current == null && shown != null -> "Son altyazı"
            !streaming -> "Kamera duraklatıldı"
            softFrames >= 2 -> "Görüntü netleşiyor…"
            first?.fromPack == true -> "GTA 6 Türkçe altyazı paketi"
            first != null -> "Cihazda Türkçe çeviri"
            output.waiting -> "Çevriliyor…"
            output.failed -> "Güvenilir çeviri bekleniyor"
            mode == CameraMode.SUBTITLES -> "Altyazı aranıyor"
            else -> "Oyun metni aranıyor"
        }
        captionDock.render(nextStatus, shown, showEnglish, packReady)
        overlay.translations = if (mode == CameraMode.SCREEN) output.showing else emptyList()
        val guidance = when {
            editing -> "Okumak istediğin alanı sürükleyerek çiz."
            controller == null -> "GTA 6’da İngilizce altyazıları aç. Portal ekranını daha geniş görmek için Yatay’a dokun."
            else -> ""
        }
        guide.update(guidance)
        guide.visibility = if (guidance.isEmpty()) View.GONE else View.VISIBLE
        cameraButton.update(if (controller != null) "Duraklat" else "Kamerayı aç")
        regionButton.isEnabled = streaming
        focusButton.isEnabled = streaming && !editing
        regionButton.update(if (editing) "Bitir" else "Alan seç")
    }

    private fun showFullTranslation() {
        val lines = output.showing.map { CameraCaption(it.turkish, it.text.source) }.ifEmpty { listOfNotNull(lastSubtitle) }
        if (lines.isEmpty()) return
        val text = lines.joinToString("\n\n") {
            if (showEnglish) "${it.turkish}\n${it.english}" else it.turkish
        }
        AlertDialog.Builder(this).setTitle(mode.label).setMessage(text).setPositiveButton("Kapat", null).show()
    }

    private fun switchMode(next: CameraMode) {
        if (mode == next) return
        mode = next
        lastSubtitle = null
        softFrames = 0
        preferences.edit().putString("mode", mode.name).apply()
        region = savedRegion()
        readingRegion = region ?: mode.defaultRegion
        refocus = streaming
        setEditing(false)
        paintModes()
    }

    private fun paintModes() = modeButtons.forEach { (pick, button) -> button.miamiChoice(pick == mode, Miami.aqua) }

    private fun setEditing(value: Boolean) {
        editing = value
        overlay.editing = value
        overlay.region = readingRegion.takeIf { value || mode == CameraMode.SUBTITLES }
        updateFrameRequest()
        session.reset(mode)
    }

    private fun saveRegion(next: TextBox) {
        region = next
        readingRegion = next
        refocus = true
        preferences.edit().putString(regionKey(), listOf(next.left, next.top, next.right, next.bottom).joinToString(",")).apply()
        setEditing(false)
    }

    private fun savedRegion(): TextBox? {
        val bounds = preferences.getString(regionKey(), null)?.split(',')?.mapNotNull(String::toDoubleOrNull)
        return if (bounds?.size == 4 && bounds.all(Double::isFinite)) {
            cameraRegion(bounds[0], bounds[1], bounds[2], bounds[3])
        } else null
    }

    private fun regionKey() = "${mode.name}.${if (landscape) "landscape" else "portrait"}"

    private fun openMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "İngilizceyi göster").setCheckable(true).setChecked(showEnglish)
            menu.add(0, 2, 0, "Okuma alanını sıfırla")
            menu.add(0, 3, 0, "GTA 6 altyazı paketi")
            menu.add(0, 4, 0, "Kullanım")
            menu.add(0, 5, 0, "Otomatik döndür")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        showEnglish = !showEnglish
                        preferences.edit().putBoolean("showEnglish", showEnglish).apply()
                        showOutput()
                    }
                    2 -> {
                        preferences.edit().remove(regionKey()).apply()
                        region = null
                        readingRegion = mode.defaultRegion
                        refocus = streaming
                        setEditing(false)
                    }
                    3 -> startActivity(Intent(this@PortalCameraActivity, GamePacksActivity::class.java))
                    4 -> AlertDialog.Builder(this@PortalCameraActivity).setTitle("Portal ekranını okut")
                        .setMessage("Yatay’a dokun ve telefonu Portal’a paralel tut. Alan seç ile altyazının etrafına çerçeve çiz. " +
                            "Odakla düğmesine veya görüntüdeki altyazıya dokun. Yazı parlaklıktan dağılıyorsa Parlaklık menüsünden Daha koyu’yu seç. " +
                            "Yakınlaştırmak için iki parmağını aç.")
                        .setPositiveButton("Tamam", null).show()
                    5 -> changeOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR)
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

    private companion object { val EXPOSURE_VALUES = floatArrayOf(-1.3f, -.7f, 0f) }
}
