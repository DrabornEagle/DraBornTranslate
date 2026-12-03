// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.camera

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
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
import com.draborneagle.draborntranslate.row
import com.draborneagle.draborntranslate.stack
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
    private val captionColors = CameraCaptionColors()
    private val recognizer = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val cameraWorker = Executors.newSingleThreadExecutor()
    private val sceneHandler = Handler(Looper.getMainLooper())
    private val sceneTick = Runnable { updateSceneFrame() }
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
    private var cameraButton: Button? = null
    private var regionButton: Button? = null
    private var focusButton: Button? = null
    private var modeButtons = emptyMap<CameraMode, Button>()
    private var angleControls: View? = null
    private var angleButtons = emptyMap<CameraAngle, Button>()
    private var wideCamera: WideCamera? = null
    private var anglesChecked = false
    private var preferredAngle = CameraAngle.NARROW
    private var usingWideLens = false
    private var changingZoom = false
    private var menu: PopupWindow? = null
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
    private var detectScenes = false
    private var estimateScenes = false
    private var loadingScenes = false
    private var sceneLoad = 0
    private var sceneIndex: CameraSceneIndex? = null
    private var scenePlayback: CameraScenePlayback? = null
    private var sceneFrame: CameraSceneFrame? = null
    private var refocus = false
    private var softFrames = 0
    private var analysisErrors = 0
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
    private val selectTimings = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadScenes(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setCameraOrientation(preferences.getInt("orientation", ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR))
        mode = CameraMode.entries.firstOrNull { it.name == preferences.getString("mode", null) } ?: CameraMode.SUBTITLES
        region = savedRegion()
        readingRegion = region ?: mode.defaultRegion
        showEnglish = preferences.getBoolean("showEnglish", false)
        detectScenes = preferences.getBoolean("detectScenes", false)
        estimateScenes = preferences.getBoolean("estimateScenes", false)
        if (savedInstanceState?.getBoolean("wideAngle") == true) preferredAngle = CameraAngle.WIDE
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
        outState.putBoolean("wideAngle", preferredAngle == CameraAngle.WIDE)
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
        prepareScenes()
        if (wanted && hasCameraPermission()) startCamera()
        showOutput()
    }

    override fun onPause() {
        resumed = false
        menu?.dismiss()
        menu = null
        stopCamera()
        super.onPause()
    }

    override fun onDestroy() {
        sceneHandler.removeCallbacks(sceneTick)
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
        val wideLens = (wideCamera as? WideCamera.Lens)
            ?.takeIf { !landscape && preferredAngle == CameraAngle.WIDE }
        usingWideLens = wideLens != null
        val analyzer = CameraFrameAnalyzer(recognizer.value, mainExecutor) { result ->
            if (controller === camera && streaming && !editing) onFrameReading(result)
        }.also { frameAnalyzer = it }
        try {
            camera.cameraSelector = wideLens?.selector ?: CameraSelector.DEFAULT_BACK_CAMERA
            camera.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            camera.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            camera.imageAnalysisOutputImageFormat = ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888
            val resolution = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
            camera.previewResolutionSelector = resolution
            camera.imageAnalysisResolutionSelector = resolution
            camera.setImageAnalysisAnalyzer(cameraWorker, analyzer)
            preview.controller = camera
            camera.bindToLifecycle(this)
            camera.tapToFocusState.observe(this) { state ->
                if (controller === camera && streaming) onTapFocusState(state)
            }
            if (!landscape) camera.zoomState.observe(this) {
                if (controller === camera) paintAngles()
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
        if (usingWideLens && (code == CameraState.ERROR_STREAM_CONFIG || code == CameraState.ERROR_CAMERA_FATAL_ERROR)) {
            recoverFromWideLens()
            return
        }
        failure = when (code) {
            CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> "Kamerayı başka bir uygulama kullanıyor."
            CameraState.ERROR_CAMERA_DISABLED -> "Android’de kamera erişimi kapalı."
            else -> "Kamera bağlantısı kesildi."
        }
        session.reset(mode)
    }

    private fun cameraFailed(error: Throwable) {
        Log.w("PortalCamera", "Kamera başlatılamadı", error)
        if (usingWideLens) {
            recoverFromWideLens()
            return
        }
        wanted = false
        failure = "Kamera başlatılamadı. Tekrar deneyin."
        stopCamera()
    }

    private fun stopCamera() {
        streaming = false
        stopScenePlayback(allowSameScene = true)
        val previous = controller
        controller = null
        usingWideLens = false
        changingZoom = false
        frameAnalyzer?.request = null
        frameAnalyzer = null
        refocus = false
        lastFocusAt = 0L
        softFrames = 0
        analysisErrors = 0
        focusRequest++
        focusNotice++
        focusStatus = null
        overlay.focus = null
        overlay.viewport = null
        overlay.region = null
        previous?.clearImageAnalysisAnalyzer()
        previous?.cameraInfo?.cameraState?.removeObservers(this)
        previous?.tapToFocusState?.removeObservers(this)
        previous?.zoomState?.removeObservers(this)
        preview.controller = null
        previous?.unbind()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (editing) setEditing(false)
        session.reset(mode)
    }

    private fun updateFrameRequest() {
        val analyzer = frameAnalyzer ?: return
        val next = if (streaming && !editing && !changingZoom && preview.width > 0 && preview.height > 0) {
            CameraFrameRequest(preview.width, preview.height, mode, region)
        } else null
        if (analyzer.request != next) analyzer.request = next
    }

    private fun resolveCameraAngles() {
        if (landscape || usingWideLens) return
        val camera = controller ?: return
        if (anglesChecked) {
            if (preferredAngle == CameraAngle.WIDE) selectAngle(CameraAngle.WIDE)
            return
        }
        val minimum = camera.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1f
        if (minimum < 1f) {
            wideCamera = WideCamera.Zoom(minimum)
            anglesChecked = true
            if (preferredAngle == CameraAngle.WIDE) selectAngle(CameraAngle.WIDE)
            return
        }
        val provider = ProcessCameraProvider.getInstance(this)
        provider.addListener({
            if (controller !== camera) return@addListener
            wideCamera = runCatching { wideRearLens(provider.get().getAvailableCameraInfos()) }
                .onFailure { Log.w("PortalCamera", "Geniş açı kamera bilgisi alınamadı", it) }
                .getOrNull()
            anglesChecked = true
            if (preferredAngle == CameraAngle.WIDE && wideCamera != null) selectAngle(CameraAngle.WIDE)
            paintAngles()
        }, mainExecutor)
    }

    private fun selectAngle(angle: CameraAngle) {
        val camera = controller ?: return
        if (!streaming || editing || changingZoom) return
        val wide = wideCamera
        if (angle == CameraAngle.WIDE && wide == null) return
        if (wide is WideCamera.Lens && usingWideLens != (angle == CameraAngle.WIDE)) {
            preferredAngle = angle
            stopCamera()
            startCamera()
            return
        }
        val zoom = camera.zoomState.value ?: return
        val ratio = if (angle == CameraAngle.WIDE && wide is WideCamera.Zoom) wide.ratio
            else 1f.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
        if (zoom.zoomRatio == ratio) {
            preferredAngle = angle
            return
        }

        changingZoom = true
        focusRequest++
        focusNotice++
        focusStatus = null
        overlay.focus = null
        refocus = true
        softFrames = 0
        updateFrameRequest()
        session.reset(mode)
        val change = camera.setZoomRatio(ratio)
        change.addListener({
            if (controller !== camera) return@addListener
            changingZoom = false
            frameAnalyzer?.ocrAfter = SystemClock.elapsedRealtime() + 180L
            updateFrameRequest()
            runCatching { change.get() }
                .onSuccess {
                    preferredAngle = angle
                    showOutput()
                }
                .onFailure { announceFocus("Kamera açısı değiştirilemedi. Tekrar deneyin.") }
        }, mainExecutor)
    }

    private fun recoverFromWideLens() {
        wideCamera = null
        preferredAngle = CameraAngle.NARROW
        stopCamera()
        startCamera()
        announceFocus("Geniş açı kamerası açılamadı.")
    }

    private fun paintAngles() {
        val controls = angleControls ?: return
        controls.visibility = if (editing) View.GONE else View.VISIBLE
        val usingWide = usingWideLens || (controller?.zoomState?.value?.zoomRatio ?: 1f) < 1f
        angleButtons.forEach { (angle, button) ->
            val wide = angle == CameraAngle.WIDE
            val enabled = streaming && !editing && !changingZoom && (!wide || wideCamera != null)
            val selected = wide == usingWide
            if (button.isSelected != selected) button.cameraLensChoice(selected, angle)
            button.isEnabled = enabled
            button.alpha = if (enabled || selected) 1f else .66f
            if (wide) button.contentDescription = if (anglesChecked && wideCamera == null)
                "Geniş açı kamerasına erişilemiyor" else angle.label
        }
    }

    private fun onFrameReading(frame: CameraFrameReading?) {
        if (frame == null) {
            analysisErrors = minOf(analysisErrors + 1, 3)
            if (analysisErrors == 3) showOutput()
            return
        }
        analysisErrors = 0
        failure = null
        readingRegion = frame.region
        overlay.viewport = frame.viewport
        overlay.region = readingRegion.takeIf { mode == CameraMode.SUBTITLES }
        if (refocus) {
            refocus = false
            focusReadingArea(showFeedback = false)
        }
        softFrames = if (frame.softEdges && frame.text.isEmpty()) minOf(softFrames + 1, 3) else 0
        if (softFrames >= 3 && SystemClock.elapsedRealtime() - lastFocusAt >= 3500L) {
            // Retry on a slightly wider point just above the text, on the same display plane.
            focusReadingArea(showFeedback = false, retry = true)
            softFrames = 0
        }
        if (detectScenes && mode == CameraMode.SUBTITLES &&
            scenePlayback?.observe(frame.text.firstOrNull()?.source, frame.observedAt) == true) {
            updateSceneFrame()
        }
        if (sceneFrame == null) session.read(frame.text)
    }

    private fun prepareScenes() {
        if (!resumed || !detectScenes || mode != CameraMode.SUBTITLES || sceneIndex != null || loadingScenes) return
        loadScenes()
    }

    private fun loadScenes(timings: Uri? = null) {
        val load = ++sceneLoad
        loadingScenes = true
        val app = applicationContext
        showOutput()
        cameraWorker.execute {
            val result = runCatching {
                if (timings == null) CameraSceneArchive.load(app) else CameraSceneArchive.install(app, timings)
            }.onFailure { Log.w("PortalCamera", "Sahne arşivi okunamadı", it) }
            mainExecutor.execute render@{
                if (isDestroyed || isFinishing || load != sceneLoad) return@render
                loadingScenes = false
                result.onSuccess { index ->
                    stopScenePlayback(allowSameScene = true)
                    sceneIndex = index
                    scenePlayback = index.takeUnless { it.isEmpty }?.let { CameraScenePlayback(it, estimateScenes) }
                }
                if (timings != null) {
                    val feedback = if (result.isSuccess) "Sahne zaman paketi yüklendi."
                        else "Paket yüklenemedi. ZIP dosyasındaki replikleri ve zaman kodlarını kontrol et."
                    Toast.makeText(this, feedback, Toast.LENGTH_LONG).show()
                }
                showOutput()
            }
        }
    }

    private fun updateSceneFrame() {
        sceneHandler.removeCallbacks(sceneTick)
        val old = sceneFrame
        sceneFrame = scenePlayback?.frame(SystemClock.elapsedRealtime())
        if ((old == null) != (sceneFrame == null)) {
            lastSubtitle = null
            session.reset(mode)
        } else if (old?.caption != sceneFrame?.caption || old?.scene !== sceneFrame?.scene) {
            showOutput()
        }
        sceneFrame?.let { frame ->
            sceneHandler.postDelayed(sceneTick, (frame.nextAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        }
    }

    private fun stopScenePlayback(allowSameScene: Boolean = false) {
        scenePlayback?.stop(suppressCurrent = !allowSameScene)
        updateSceneFrame()
    }

    private fun toggleSceneDetection() {
        detectScenes = !detectScenes
        preferences.edit().putBoolean("detectScenes", detectScenes).apply()
        if (detectScenes) {
            switchMode(CameraMode.SUBTITLES)
            prepareScenes()
        } else stopScenePlayback(allowSameScene = true)
        showOutput()
    }

    private fun toggleSceneEstimates() {
        estimateScenes = !estimateScenes
        preferences.edit().putBoolean("estimateScenes", estimateScenes).apply()
        stopScenePlayback(allowSameScene = true)
        scenePlayback = sceneIndex?.takeUnless { it.isEmpty }?.let { CameraScenePlayback(it, estimateScenes) }
        showOutput()
    }

    private fun setCameraOrientation(value: Int) {
        if (requestedOrientation != value) requestedOrientation = value
    }

    private fun changeOrientation(value: Int) {
        preferences.edit().putInt("orientation", value).apply()
        setCameraOrientation(value)
    }

    private fun focusReadingArea(showFeedback: Boolean, retry: Boolean = false) {
        val camera = controller ?: return
        val info = camera.cameraInfo ?: return
        val control = camera.cameraControl ?: return
        if (showFeedback) refocus = false
        val x = (readingRegion.centerX * preview.width).toFloat()
        val center = (readingRegion.centerY * preview.height).toFloat()
        val y = if (retry) center - (readingRegion.height * preview.height * .25).toFloat() else center
        val factory = preview.meteringPointFactory
        val focusPoint = factory.createPoint(x, y, if (retry) .26f else .16f)
        val exposurePoint = factory.createPoint(x, center, .26f)
        lastFocusAt = SystemClock.elapsedRealtime()
        val focus = FocusMeteringAction.Builder(focusPoint, FocusMeteringAction.FLAG_AF)
        if (!info.isFocusMeteringSupported(focus.build())) {
            if (showFeedback) announceFocus("Bu kamerada bölgeye odaklama desteklenmiyor.")
            return
        }
        val id = ++focusRequest
        frameAnalyzer?.ocrAfter = lastFocusAt + 360L
        if (showFeedback) announceFocus("Odaklanıyor…", CameraFocusMark(x, y, Miami.lavender), 4500)
        val action = control.startFocusAndMetering(focus
            .addPoint(exposurePoint, FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3200, TimeUnit.MILLISECONDS).build())
        action.addListener({
            if (controller !== camera || id != focusRequest) return@addListener
            val locked = runCatching { action.get().isFocusSuccessful }.getOrDefault(false)
            if (locked) frameAnalyzer?.ocrAfter = maxOf(lastFocusAt + 180L, SystemClock.elapsedRealtime() + 70L)
            if (showFeedback) {
                val mark = CameraFocusMark(x, y, if (locked) Miami.aqua else Miami.coral)
                announceFocus(if (locked) "Odaklandı" else "Netlenmedi. Portal ekranına dokun.", mark)
            }
        }, mainExecutor)
    }

    private fun onTapFocusState(state: Int) {
        when (state) {
            CameraController.TAP_TO_FOCUS_STARTED -> {
                focusRequest++
                refocus = false
                lastFocusAt = SystemClock.elapsedRealtime()
                frameAnalyzer?.ocrAfter = lastFocusAt + 360L
                announceFocus("Odaklanıyor…", ms = 4500)
            }
            CameraController.TAP_TO_FOCUS_FOCUSED -> {
                frameAnalyzer?.ocrAfter = maxOf(lastFocusAt + 180L, SystemClock.elapsedRealtime() + 70L)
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

    private fun createHeader() = row().apply {
        val height = dp(if (landscape) 40 else 48)
        val inset = if (landscape) 3 else 4
        val padding = dp(if (landscape) 5 else 12)
        setPadding(padding, dp(1), padding, dp(if (landscape) 1 else 4))
        addView(cameraIcon(R.drawable.ic_arrow_back, "Geri", Miami.coral, inset) { finish() },
            LinearLayout.LayoutParams(height, height))
        if (landscape) {
            addView(createLandscapeControls(inset), LinearLayout.LayoutParams(-2, height).apply {
                marginStart = dp(4)
            })
        }
        addView(copy("Canlı Kamera Çevirisi", if (landscape) 16 else 18, Palette.white, true).apply {
            includeFontPadding = false
            maxLines = if (landscape) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(9)
            marginEnd = dp(6)
        })
        addView(cameraAction(if (landscape) "Dikey" else "Yatay", Miami.pink, inset) {
            changeOrientation(if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        }.apply { if (landscape) compactHeaderAction() }, LinearLayout.LayoutParams(-2, height).apply { marginEnd = dp(4) })
        addView(cameraIcon(R.drawable.ic_more_vert, "Kamera ayarları", Miami.lavender, inset, ::openMenu),
            LinearLayout.LayoutParams(height, height))
    }

    private fun createLandscapeControls(inset: Int) = row().apply {
        val labelsFit = resources.configuration.screenWidthDp >= 660 && resources.configuration.fontScale < 1.25f
        addView(cameraAction("Kontroller", Miami.aqua, inset) {}.apply {
            compactHeaderAction()
            val chevron = getDrawable(android.R.drawable.arrow_down_float)?.mutate()?.apply {
                setTint(Miami.aqua)
                setBounds(0, 0, dp(10), dp(10))
            }
            compoundDrawablePadding = dp(5)
            setCompoundDrawablesRelative(null, null, chevron, null)
            setOnClickListener { openControls(this) }
        }, LinearLayout.LayoutParams(-2, -1))
        val focus = landscapeShortcut("Odakla", R.drawable.ic_camera_translate, Miami.lavender, labelsFit, inset) {
            focusReadingArea(showFeedback = true)
        }.also { focusButton = it }
        val area = landscapeShortcut(regionActionLabel, R.drawable.ic_focus_region, Miami.coral, labelsFit, inset) {
            setEditing(!editing)
        }.also { regionButton = it }
        val brightness = landscapeShortcut("Parlaklık", android.R.drawable.ic_menu_day, Miami.pink, labelsFit, inset,
            ::showExposureOptions)
        listOf(focus, area, brightness).forEach { button ->
            addView(button, LinearLayout.LayoutParams(if (labelsFit) -2 else dp(42), -1).apply { marginStart = dp(4) })
        }
    }

    private fun landscapeShortcut(label: String, icon: Int, accent: Int, withLabel: Boolean, inset: Int, action: () -> Unit) =
        cameraAction(if (withLabel) label else "", accent, inset, action).apply {
            compactHeaderAction()
            val padding = dp(if (withLabel) 8 else 13)
            setPaddingRelative(padding, 0, padding, 0)
            isSingleLine = true
            gravity = Gravity.CENTER
            contentDescription = label
            tooltipText = label
            val glyph = getDrawable(icon)?.mutate()?.apply {
                setTint(accent)
                setBounds(0, 0, dp(16), dp(16))
            }
            compoundDrawablePadding = if (withLabel) dp(5) else 0
            setCompoundDrawablesRelative(glyph, null, null, null)
        }

    private fun Button.compactHeaderAction() {
        textSize = 13f
        minimumWidth = 0
        minWidth = 0
    }

    private fun createScreen() {
        preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            contentDescription = "Odaklamak için kamera görüntüsüne dokun"
        }
        overlay = CameraOverlay(this, ::saveRegion)
        guide = copy("", 15, Palette.white, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(11), dp(16), dp(11))
            background = cameraGlass(Miami.coral)
        }
        val viewer = FrameLayout(this).apply {
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(this@PortalCameraActivity.overlay, FrameLayout.LayoutParams(-1, -1))
            if (!landscape) {
                addView(createAngleControls(), FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(10)
                    marginEnd = dp(10)
                })
            }
            addView(guide, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
            })
        }
        captionDock = CameraCaptionDock(this, landscape, captionColors, ::showFullTranslation, { stopScenePlayback() }) {
            startActivity(Intent(this, GamePacksActivity::class.java))
        }
        val body = stack().apply {
            if (landscape) {
                addView(viewer, LinearLayout.LayoutParams(-1, 0, 1f))
            } else {
                modeButtons = CameraMode.entries.associateWith { pick ->
                    cameraAction(pick.label, if (pick == CameraMode.SUBTITLES) Miami.aqua else Miami.lavender) { switchMode(pick) }
                }
                val camera = cameraAction(cameraActionLabel, Miami.aqua, action = ::toggleCamera).also { cameraButton = it }
                val area = cameraAction(regionActionLabel, Miami.coral) { setEditing(!editing) }.also { regionButton = it }
                val focus = cameraAction("Odakla", Miami.lavender) { focusReadingArea(showFeedback = true) }.also { focusButton = it }
                val brightness = cameraAction("Parlaklık", Miami.pink, action = ::showExposureOptions)
                addView(actionRow(modeButtons.getValue(CameraMode.SUBTITLES), modeButtons.getValue(CameraMode.SCREEN)))
                addView(viewer, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
                addBelow(actionRow(camera, area), 8)
                addBelow(actionRow(focus, brightness), 5)
            }
            val dockHeight = cameraCaptionDockHeight(resources.configuration.screenHeightDp, landscape)
            addView(captionDock, LinearLayout.LayoutParams(if (landscape) -2 else -1, dp(dockHeight)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(if (landscape) 3 else 8)
            })
        }
        cameraPage(stack().apply {
            addView(createHeader())
            val side = dp(if (landscape) 5 else 12)
            body.setPadding(side, 0, side, dp(if (landscape) 3 else 10))
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        preview.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateFrameRequest() }
        preview.previewStreamState.observe(this) { state ->
            val active = state == PreviewView.StreamState.STREAMING && controller != null
            val wasStreaming = streaming
            streaming = active
            updateFrameRequest()
            if (active && !wasStreaming) {
                refocus = true
                applyExposure()
                resolveCameraAngles()
            } else if (wasStreaming && !active) {
                overlay.viewport = null
                overlay.region = null
                session.reset(mode)
            }
            showOutput()
        }
        paintModes()
    }

    private fun createAngleControls() = row().apply {
        background = cameraGlass(Miami.aqua, 24)
        setPadding(dp(4), 0, dp(4), 0)
        angleButtons = CameraAngle.entries.associateWith { angle ->
            val accent = if (angle == CameraAngle.NARROW) Miami.aqua else Miami.pink
            cameraAction(angle.label, accent) { selectAngle(angle) }.apply {
                textSize = 12f
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                isSingleLine = true
                setPadding(dp(11), 0, dp(11), 0)
                cameraLensChoice(angle == CameraAngle.NARROW, angle)
            }.also { button ->
                addView(button, LinearLayout.LayoutParams(-2, dp(44)).apply {
                    if (angle == CameraAngle.WIDE) marginStart = dp(4)
                })
            }
        }
    }.also { angleControls = it }

    private fun showOutput() {
        val scene = sceneFrame
        val detected = scenePlayback?.sceneAt(SystemClock.elapsedRealtime())
        val first = output.showing.firstOrNull()
        val current = first?.let { CameraCaption(it.turkish, it.text.source) }
        if (scene == null && mode == CameraMode.SUBTITLES && current != null) lastSubtitle = current
        val shown = if (scene != null) scene.caption else current ?: lastSubtitle
        val nextStatus = failure ?: focusStatus ?: when {
            editing -> "Okuma alanı seçiliyor"
            controller != null && !streaming -> "Kamera açılıyor…"
            changingZoom -> "Kamera açısı değişiyor…"
            scene != null -> if (scene.scene.estimated) "Tahmini takip · ${scene.scene.identity.missionName}"
                else "Zaman kodlu takip · ${scene.scene.identity.missionName}"
            !streaming -> "Kamera duraklatıldı"
            analysisErrors >= 3 -> "Metin okuma yeniden deneniyor…"
            softFrames >= 2 -> "Görüntü netleşiyor…"
            detectScenes && mode == CameraMode.SUBTITLES && loadingScenes -> "Sahne arşivi yükleniyor…"
            detectScenes && mode == CameraMode.SUBTITLES && scenePlayback == null -> "Sahne arşivi açılamadı"
            detectScenes && detected != null && mode == CameraMode.SUBTITLES ->
                "${detected.identity.missionName} · ${detected.identity.sceneName}" +
                    if (detected.estimated) " · Zaman kodu yok" else ""
            first?.fromPack == true -> "GTA 6 Türkçe altyazı paketi"
            first != null -> "Cihazda Türkçe çeviri"
            output.waiting -> "Çevriliyor…"
            output.failed -> "Güvenilir çeviri bekleniyor"
            detectScenes && mode == CameraMode.SUBTITLES -> "Sinematik sahne aranıyor"
            current == null && shown != null -> "Son altyazı"
            mode == CameraMode.SUBTITLES -> "Altyazı aranıyor"
            else -> "Oyun metni aranıyor"
        }
        captionDock.render(nextStatus, shown, showEnglish, packReady, colorSpeakers = mode == CameraMode.SUBTITLES,
            followingScene = scene != null)
        overlay.translations = if (mode == CameraMode.SCREEN) output.showing else emptyList()
        val guidance = when {
            editing -> "Okumak istediğin alanı sürükleyerek çiz."
            controller == null -> "GTA 6’da İngilizce altyazıları aç ve kamerayı Portal ekranına tut."
            else -> ""
        }
        guide.update(guidance)
        guide.visibility = if (guidance.isEmpty()) View.GONE else View.VISIBLE
        cameraButton?.update(cameraActionLabel)
        regionButton?.isEnabled = canSelectRegion
        focusButton?.isEnabled = canFocus
        regionButton?.let { button ->
            if (button.text.isNotEmpty()) button.update(regionActionLabel)
            if (landscape) {
                button.contentDescription = regionActionLabel
                button.tooltipText = regionActionLabel
            }
        }
        paintAngles()
    }

    private fun showFullTranslation() {
        val lines = if (sceneFrame != null) listOfNotNull(sceneFrame?.caption) else
            output.showing.map { CameraCaption(it.turkish, it.text.source) }.ifEmpty { listOfNotNull(lastSubtitle) }
        if (lines.isEmpty()) return
        val text = lines.joinToString("\n\n") {
            if (showEnglish && it.english.isNotBlank()) "${it.turkish}\n${it.english}" else it.turkish
        }
        val message = if (mode == CameraMode.SUBTITLES) captionColors.style(text) else text
        val identity = sceneFrame?.scene?.identity ?: scenePlayback?.sceneAt(SystemClock.elapsedRealtime())?.identity
        val title = identity?.let { "${it.missionName} · ${it.sceneName}" } ?: mode.label
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("Kapat", null).show()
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
        prepareScenes()
    }

    private fun paintModes() = modeButtons.forEach { (pick, button) ->
        button.cameraChoice(pick == mode, if (pick == CameraMode.SUBTITLES) Miami.aqua else Miami.lavender)
    }

    private fun setEditing(value: Boolean) {
        editing = value
        overlay.editing = value
        overlay.region = readingRegion.takeIf { value || streaming && mode == CameraMode.SUBTITLES }
        updateFrameRequest()
        stopScenePlayback(allowSameScene = true)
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

    private val cameraActionLabel get() = if (controller != null) "Duraklat" else "Kamerayı aç"
    private val regionActionLabel get() = if (editing) "Bitir" else "Alan seç"
    private val canSelectRegion get() = streaming && !changingZoom
    private val canFocus get() = canSelectRegion && !editing

    private fun openControls(anchor: View) {
        if (menu?.isShowing == true) {
            menu?.dismiss()
            return
        }
        menu = showCameraOptions(anchor, listOf(
            CameraMenuOption(CameraMode.SUBTITLES.label, R.drawable.ic_mission_text, Miami.aqua, mode == CameraMode.SUBTITLES) {
                switchMode(CameraMode.SUBTITLES)
            },
            CameraMenuOption(CameraMode.SCREEN.label, R.drawable.ic_camera_translate, Miami.lavender, mode == CameraMode.SCREEN) {
                switchMode(CameraMode.SCREEN)
            },
            CameraMenuOption(cameraActionLabel, if (controller == null) R.drawable.ic_portal_play
                else android.R.drawable.ic_media_pause, Miami.aqua, action = ::toggleCamera),
            sceneDetectionOption(),
        ), columns = 2, align = Gravity.START)
    }

    private fun sceneDetectionOption() = CameraMenuOption("Sahne algılama", android.R.drawable.ic_media_play,
        Miami.pink, detectScenes, action = ::toggleSceneDetection)

    private fun openMenu(anchor: View) {
        menu?.dismiss()
        val options = listOf(
            CameraMenuOption("İngilizceyi göster", R.drawable.ic_mission_text, Miami.aqua, showEnglish) {
                showEnglish = !showEnglish
                preferences.edit().putBoolean("showEnglish", showEnglish).apply()
                showOutput()
            },
            CameraMenuOption("Okuma alanını sıfırla", R.drawable.ic_focus_region, Miami.coral) {
                preferences.edit().remove(regionKey()).apply()
                region = null
                readingRegion = mode.defaultRegion
                refocus = streaming
                setEditing(false)
            },
            CameraMenuOption("GTA 6 altyazı paketi", R.drawable.ic_game_package, Miami.lavender) {
                startActivity(Intent(this, GamePacksActivity::class.java))
            },
            CameraMenuOption("Sahne zaman paketi yükle", R.drawable.ic_game_package, Miami.aqua, enabled = !loadingScenes) {
                selectTimings.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            },
            CameraMenuOption("Tahmini sinematik takibi", android.R.drawable.ic_media_play, Miami.coral, estimateScenes,
                action = ::toggleSceneEstimates),
            CameraMenuOption("Kullanım", R.drawable.ic_portal_steps, Miami.pink, action = ::showUsage),
            CameraMenuOption("Otomatik döndür", android.R.drawable.ic_menu_rotate, Palette.blue,
                requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR) {
                changeOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR)
            },
        )
        menu = showCameraOptions(anchor, if (landscape) options else listOf(sceneDetectionOption()) + options)
    }

    private fun showUsage() {
        AlertDialog.Builder(this).setTitle("Portal ekranını okut")
            .setMessage("GTA 6’da İngilizce altyazıları aç ve telefonu Portal’a paralel tut. " +
                "Alan seç ile altyazının etrafına çerçeve çiz. " +
                "Odakla düğmesine veya görüntüdeki altyazıya dokun. Yazı parlaklıktan dağılıyorsa Parlaklık menüsünden Daha koyu’yu seç. " +
                "Dikeyde daha geniş bir görüntü için Geniş açı’ya dokun. Yakınlaştırmak için iki parmağını aç.\n\n" +
                "Yatayda Kontroller, dikeyde üç nokta menüsünden Sahne algılama’yı aç. Sahne eşleşince " +
                "zaman kodu varsa Türkçe altyazı otomatik devam eder. Zaman paketi üç nokta menüsünden yüklenir. " +
                "Zaman kodu olmayan sinematikler için aynı menüden Tahmini sinematik takibi’ni açabilirsin. " +
                "Oyunu duraklatır veya sahneyi atlarsan Takibi durdur’a dokun. Yeniden eşlemek için kamerayı altyazıya tut.")
            .setPositiveButton("Tamam", null).show()
    }

    private fun TextView.update(value: String) {
        if (text != value) text = value
    }

    private companion object { val EXPOSURE_VALUES = floatArrayOf(-1.3f, -.7f, 0f) }
}
