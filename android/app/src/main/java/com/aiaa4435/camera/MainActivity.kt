package com.aiaa4435.camera

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.annotation.OptIn
import com.aiaa4435.camera.databinding.ActivityMainBinding
import com.aiaa4435.camera.detect.AnalyzedFrame
import com.aiaa4435.camera.detect.CandidateFrames
import com.aiaa4435.camera.detect.CompositionScorer
import com.aiaa4435.camera.detect.FrameAnalyzer
import com.aiaa4435.camera.detect.FrameMetrics
import com.aiaa4435.camera.detect.FramingAdvisor
import com.aiaa4435.camera.detect.FramingMotionGate
import com.aiaa4435.camera.detect.FramingProposal
import com.aiaa4435.camera.detect.GyroTracker
import com.aiaa4435.camera.detect.LockPhase
import com.aiaa4435.camera.detect.LockSeed
import com.aiaa4435.camera.detect.MotionDetector
import com.aiaa4435.camera.detect.PreferenceLearner
import com.aiaa4435.camera.detect.ScoreBarFeedback
import com.aiaa4435.camera.detect.Subject
import com.aiaa4435.camera.detect.SubjectLock
import com.aiaa4435.camera.detect.SubjectPipeline
import com.aiaa4435.camera.detect.SubjectPoint
import com.aiaa4435.camera.detect.SubjectSelection
import com.aiaa4435.camera.detect.TappedSubjectDetector
import com.aiaa4435.camera.detect.TierIndicator
import com.aiaa4435.camera.log.AppLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@OptIn(ExperimentalCamera2Interop::class)
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var analysisExecutor: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null

    private var frameAnalyzer: FrameAnalyzer? = null
    private var cameraGeneration = 0
    private var previewActive = false
    private var cameraUsesRealtimeClock = false
    private var lastDetection: AnalyzedFrame? = null
    private var anchorCropX = 1f
    private var anchorCropY = 1f
    private var anchorZoom = 1f
    private var hudVisible = true
    private var perfVisible = false

    // P3：显著区域检测 + 构图评分
    private val subjectPipeline = SubjectPipeline()
    /** 当前显著区域（AI 认为的视觉焦点） */
    private var salient: Subject? = null
    private val scoreFeedback = ScoreBarFeedback()
    private var lastScoreDisplay: ScoreBarFeedback.Display? = null
    private var lastScoreInputAtMs = -1L
    /** 最近一次检测耗时 */
    private var lastDetectMs = 0L
    /** 检测错误信息 */
    private var lastSubjectError: String? = null
    /** 运动检测：区分手抖 / 微调 / 真实移动，决定何时更新分数 */
    private val motionDetector = MotionDetector()
    private val scoreMotionDetector = MotionDetector(movingThreshold = 0.055f, settleMs = 350L)
    /** 最佳构图当前是否显示 */
    private var bestFrameVisible = false
    private val framingAdvisor = FramingAdvisor()
    private val framingMotion = FramingMotionGate()
    private var framingOpen = false
    private var focusFraming = false
    private var subjectSelection: SubjectSelection? = null
    private var lockPhase: LockPhase? = null
    private var bridgeUntilMs = -1L
    private var lockTapStartedMs = -1L
    private var selectionId = 0
    private var captureInProgress = false
    private val photoStore by lazy { FramedPhotoStore(contentResolver) }

    // P4：个性化偏好学习（P-Module）
    private val prefLearner = PreferenceLearner()
    private lateinit var prefStore: PreferenceStore

    // P2-b2：水平仪 + 校准
    private lateinit var sensorLevel: SensorLevel
    private lateinit var calibration: LevelCalibration
    private var calibrating = false
    /** 进入校准模式那一刻的相机画面角度，用来算镜头装配偏差 */
    private var calibEntryHorizon = 0f
    private var calibEntryValid = false
    /** 最近一次水平仪读数 */
    private var lastRoll = 0f
    private var lastPitch = 0f
    private var sensorValid = false
    private var lastSensorReadingAtMs = -1L

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_AUTO
    private var showGrid = true
    /** 三分线开关（和网格共用同一组线，任一开启即显示） */
    private var showThirds = false
    /** 构图评分开关 */
    private var showScore = true
    /** 水平仪开关 */
    private var showLevel = false

    private var minZoom = 1f
    private var maxZoom = 1f
    private var currentZoom = 1f
    private var analysisZoom = 1f

    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector


    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else Toast.makeText(this, "需要相机权限才能拍照", Toast.LENGTH_LONG).show()
    }

    private val legacyPhotoPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) takePhoto()
        else Toast.makeText(this, "需要存储权限才能保存到相册", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 保持屏幕常亮（相机 App 常态）
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        cameraExecutor = Executors.newSingleThreadExecutor()
        analysisExecutor = Executors.newSingleThreadExecutor()

        AppLog.init(this)
        AppLog.i("App", "onCreate v${BuildConfig.VERSION_NAME}")

        sensorLevel = SensorLevel(this)
        calibration = LevelCalibration(this)
        prefStore = PreferenceStore(this)
        prefStore.load(prefLearner)
        // 恢复上次学到的权重，否则今天学到的东西明天就忘了
        CompositionScorer.setPersonalWeights(prefLearner.weights)

        setupGestures()
        setupButtons()
        setupZoomPresets()
        setupAnalysis()
        setupLevelSensor()
        binding.previewView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val sizeChanged = right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop
            if (sizeChanged && camera != null) startCamera()
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    /* ==================== 手势 ==================== */

    private fun setupGestures() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = (currentZoom * detector.scaleFactor).coerceIn(minZoom, maxZoom)
                setZoom(target)
                binding.zoomLabel.visibility = View.VISIBLE
                binding.zoomLabel.text = String.format(Locale.US, "%.1fx", currentZoom)
                return true
            }
        })

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (framingOpen && focusFraming) selectFramingSubject(e.x, e.y)
                tapToFocus(e.x, e.y)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                // 长按：锁定 AE/AF（专业相机做法，效果最明显）
                lockFocus(e.x, e.y)
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                // 双击：1x <-> 2x
                val target = if (currentZoom > 1.05f) minZoom else 2f.coerceAtMost(maxZoom)
                setZoomAnimated(target)
                return true
            }
        })

        binding.previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            // 缩放结束后隐藏倍数提示
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                mainHandler.postDelayed({
                    if (!scaleDetector.isInProgress) binding.zoomLabel.visibility = View.GONE
                }, 1200)
            }
            true
        }
    }

    /* ==================== 对焦 ==================== */

    private fun tapToFocus(x: Float, y: Float) {
        val cam = camera ?: return

        // 先取消上一次的对焦，再发起新的（否则部分机型不生效）
        cam.cameraControl.cancelFocusAndMetering()

        binding.focusRing.beginFocus(x, y)

        val point = binding.previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        ).setAutoCancelDuration(5, TimeUnit.SECONDS).build()

        val future = cam.cameraControl.startFocusAndMetering(action)

        // 用真实结果驱动 UI：成功变绿、失败变红
        future.addListener({
            try {
                val success = future.get().isFocusSuccessful
                runOnUiThread { binding.focusRing.setFocusResult(success) }
            } catch (e: Exception) {
                runOnUiThread { binding.focusRing.setFocusResult(false) }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun lockFocus(x: Float, y: Float) {
        val cam = camera ?: return
        cam.cameraControl.cancelFocusAndMetering()

        binding.focusRing.lock(x, y)

        val point = binding.previewView.meteringPointFactory.createPoint(x, y)
        // 锁定：持续时间设很长（100 秒），等于锁住
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        ).setAutoCancelDuration(100, TimeUnit.SECONDS).build()

        cam.cameraControl.startFocusAndMetering(action)
        Toast.makeText(this, "AE/AF 已锁定（再点一下可解除）", Toast.LENGTH_SHORT).show()
    }

    /* ==================== 缩放 ==================== */

    private fun setZoom(ratio: Float) {
        val cam = camera ?: return
        currentZoom = ratio.coerceIn(minZoom, maxZoom)
        cam.cameraControl.setZoomRatio(currentZoom)
        updateZoomPresetSelection()
    }

    private fun setZoomAnimated(ratio: Float) {
        setZoom(ratio)
        binding.zoomLabel.visibility = View.VISIBLE
        binding.zoomLabel.text = String.format(Locale.US, "%.1fx", currentZoom)
        mainHandler.postDelayed({ binding.zoomLabel.visibility = View.GONE }, 1200)
    }

    private fun setupZoomPresets() {
        binding.btnZoom1.setOnClickListener { setZoomAnimated(1f) }
        binding.btnZoom2.setOnClickListener { setZoomAnimated(2f.coerceAtMost(maxZoom)) }
        binding.btnZoomMax.setOnClickListener { setZoomAnimated(maxZoom) }
    }

    private fun updateZoomPresetSelection() {
        val near = { v: Float -> Math.abs(currentZoom - v) < 0.15f }
        markSelected(binding.btnZoom1, near(1f))
        markSelected(binding.btnZoom2, near(2f.coerceAtMost(maxZoom)))
        markSelected(binding.btnZoomMax, near(maxZoom))
    }

    private fun markSelected(v: android.widget.Button, selected: Boolean) {
        v.setTextColor(if (selected) Color.parseColor("#3FD6C0") else Color.WHITE)
        v.alpha = if (selected) 1f else 0.75f
    }

    /* ==================== 帧分析 + 主体检测（P2/P3） ==================== */

    /** 最近一帧的几何指标（用于拿真实分析尺寸做坐标映射） */
    @Volatile
    private var lastFrameMetrics: FrameMetrics? = null
    private var lastFrameMetricsAtMs = -1L

    // P5：陀螺仪跟踪（框钉在物体上，不抖）
    private var gyroTracker: GyroTracker? = null
    private var frameLoopRunning = false
    private var arCapability: ArCoreCapability.Capability? = null

    private fun startFrameLoop() {
        if (frameLoopRunning) return
        frameLoopRunning = true
        val choreographer = android.view.Choreographer.getInstance()
        val callback = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!frameLoopRunning) return
                val now = SystemClock.elapsedRealtimeNanos()
                val nowMs = now / 1_000_000
                updateTrackedSubject(now)
                if (framingOpen) renderFraming(nowMs)
                if (lastScoreInputAtMs >= 0 && nowMs - lastScoreInputAtMs >= 420L && !scoreFeedback.interrupted) {
                    scoreFeedback.interrupt(nowMs)
                }
                if (showScore && scoreFeedback.interrupted) renderScoreBar(nowMs)
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(callback)
        frameLoopCallback = callback
    }

    private var frameLoopCallback: android.view.Choreographer.FrameCallback? = null

    private fun stopFrameLoop() {
        frameLoopRunning = false
        frameLoopCallback?.let { android.view.Choreographer.getInstance().removeFrameCallback(it) }
        frameLoopCallback = null
    }

    private fun setupAnalysis() {
        gyroTracker = GyroTracker(this)
        val cap = ArCoreCapability.check(this)
        arCapability = cap
        AppLog.i("ArCore", cap.summary)

        binding.hud.setOnClickListener {
            hudVisible = !hudVisible
            binding.hud.visibility = if (hudVisible) View.VISIBLE else View.GONE
        }
    }

    private fun shiftFromAnchor(toNanos: Long): Pair<Float, Float>? {
        val anchor = subjectPipeline.anchorNanos ?: return null
        return gyroTracker?.shift(
            anchor, toNanos, lensFacing == CameraSelector.LENS_FACING_FRONT,
            anchorCropX, anchorCropY, anchorZoom
        )
    }

    private fun updateTrackedSubject(nowNanos: Long) {
        val nowMs = nowNanos / 1_000_000
        if (lockPhase == LockPhase.BRIDGING && nowMs >= bridgeUntilMs && salient != null) {
            subjectPipeline.reset()
        }
        val subject = subjectPipeline.tick(nowMs, shiftFromAnchor(nowNanos))
        if (subject == salient) return
        salient = subject
        binding.subjectOverlay.update(subject)
        if (subject == null) binding.subjectOverlay.showBestFrame(null)
    }

    private fun clearCompositionFeedback() {
        scoreFeedback.reset()
        lastScoreInputAtMs = -1L
        renderScoreBar()
        binding.subjectOverlay.showBestFrame(null)
    }

    private fun resetTracking(keepSelection: Boolean = false) {
        if (!keepSelection) updateSubjectSelection(null)
        lockPhase = if (keepSelection) LockPhase.SEARCHING else null
        bridgeUntilMs = -1L
        binding.subjectOverlay.showLockPrediction(false)
        lockTapStartedMs = -1L
        framingAdvisor.reset()
        framingMotion.reset()
        subjectPipeline.reset()
        motionDetector.reset()
        scoreMotionDetector.reset()
        salient = null
        lastDetection = null
        binding.subjectOverlay.update(null)
        binding.subjectOverlay.showFramingCrop(null)
        clearCompositionFeedback()
    }

    private val horizonAngle: Float get() = lastFrameMetrics?.horizonAngle ?: 0f
    private val horizonValid: Boolean get() = (lastFrameMetrics?.horizonConfidence ?: 0f) > 0.2f
    private val calibratedHorizon: Float get() = horizonAngle - calibration.sensorOffsetDeg

    private fun onAnalyzedFrame(frame: AnalyzedFrame) {
        val selection = subjectSelection
        if (frame.selectionId != selection?.id) return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val nowMs = nowNs / 1_000_000
        lastScoreInputAtMs = nowMs
        val timed = cameraUsesRealtimeClock && frame.captureNanos in 1..nowNs
        val captureMs = if (timed) frame.captureNanos / 1_000_000 else nowMs
        val fresh = nowMs - captureMs < 400
        if (fresh && frame.metrics != null) {
            lastFrameMetrics = frame.metrics
            lastFrameMetricsAtMs = captureMs
        }
        if (framingOpen && focusFraming && selection == null) {
            scoreFeedback.interrupt(nowMs)
            renderScoreBar(nowMs)
            return
        }
        val detected = frame.subject.takeIf { fresh }
        val receivedPhase = frame.lock?.phase
        val phase = if (!fresh && receivedPhase == LockPhase.FOUND) {
            if (salient == null && lockPhase == LockPhase.SEARCHING) LockPhase.SEARCHING else LockPhase.BRIDGING
        } else {
            receivedPhase
        }
        if (lockPhase != phase) {
            lockPhase = phase
            bridgeUntilMs = if (phase == LockPhase.BRIDGING) nowMs + SubjectLock.BridgeMs else -1L
            binding.subjectOverlay.showLockPrediction(phase == LockPhase.BRIDGING)
            if (selection != null) Log.i("PhotoTargetLock", "selection=${selection.id} phase=$phase")
        }
        if (lockTapStartedMs >= 0 && phase != null && phase != LockPhase.SEARCHING) {
            Log.i("PhotoTargetLock", "selection=${selection?.id} first=$phase tap_to_result_ms=${nowMs - lockTapStartedMs}")
            lockTapStartedMs = -1L
        }
        val aligned = timed && gyroTracker?.hasSampleAt(frame.captureNanos) == true

        lastDetectMs = frame.detectMs
        lastDetection = frame.takeIf { detected != null }
        val shift = if (aligned) shiftFromAnchor(frame.captureNanos) else null
        if (selection != null && detected == null && phase != LockPhase.BRIDGING) {
            subjectPipeline.reset()
        } else {
            subjectPipeline.accept(detected, nowMs, captureMs, frame.captureNanos, aligned, shift)
        }
        if (detected != null) {
            anchorCropX = frame.cropFractionX
            anchorCropY = frame.cropFractionY
            anchorZoom = analysisZoom
        }
        updateTrackedSubject(nowNs)

        val subject = salient
        val readyToScore = detected != null && subject != null
        if (detected != null && subject != null) {
            motionDetector.update(detected.cx, detected.cy, nowMs)
            scoreMotionDetector.update(subject.cx, subject.cy, nowMs)
        } else {
            motionDetector.reset()
        }
        val turning = movingForFraming(nowMs, readyToScore && motionDetector.lastDisplacement > 0.065f)
        val angularSpeed = gyroTracker?.angularSpeedAt(nowNs) ?: 0f
        if (angularSpeed >= 0.75f) scoreMotionDetector.markTurning(nowMs)

        if (detected == null || subject == null) {
            scoreFeedback.interrupt(nowMs)
        } else if (!scoreMotionDetector.settled) {
            scoreFeedback.interrupt(nowMs, moving = true)
        } else {
            val refresh = scoreMotionDetector.shouldRefresh(nowMs) || scoreFeedback.needsSample(nowMs)
            val sample = if (refresh) CompositionScorer.score(subject, calibratedHorizon, horizonValid) else null
            scoreFeedback.update(sample, nowMs)
        }
        if (detected == null || subject == null || turning || !motionDetector.settled) {
            binding.subjectOverlay.showBestFrame(null)
        } else if (bestFrameVisible) {
            val best = CandidateFrames.generate(subject, calibratedHorizon, horizonValid)
                .firstOrNull()?.takeUnless { it.name == "当前" }
            binding.subjectOverlay.showBestFrame(best)
        }
        renderScoreBar(nowMs)
        if (framingOpen && focusFraming && selection != null) {
            framingAdvisor.observe(detected, captureMs, moving = turning)
            renderFraming(nowMs)
        }
        if (fresh && frame.metrics != null) updateHud(frame.metrics)
    }

    private fun updateSubjectSelection(selection: SubjectSelection?) {
        subjectSelection = selection
        frameAnalyzer?.selection = selection
    }

    private fun selectFramingSubject(x: Float, y: Float) {
        val view = binding.previewView
        if (imageAnalysis == null || view.width <= 0 || view.height <= 0) return
        val hint = SubjectPoint(
            (x / view.width).coerceIn(0f, 1f), (y / view.height).coerceIn(0f, 1f)
        )
        val afterNanos = if (cameraUsesRealtimeClock) SystemClock.elapsedRealtimeNanos() else null
        updateSubjectSelection(SubjectSelection(++selectionId, hint, afterNanos))
        resetTracking(keepSelection = true)
        lockTapStartedMs = SystemClock.elapsedRealtime()
        renderFraming()
    }

    private fun setFramingOpen(open: Boolean) {
        if (open && bestFrameVisible) toggleBestFrame()
        framingOpen = open
        binding.framingPanel.visibility = if (open) View.VISIBLE else View.GONE
        binding.btnFraming.text = if (open) "收起方案" else "构图方案"
        if (!open) {
            frameAnalyzer?.requireSelection = false
            if (subjectSelection != null) resetTracking()
            binding.subjectOverlay.showFramingCrop(null)
        } else {
            chooseFraming(focus = false)
        }
    }

    private fun chooseFraming(focus: Boolean) {
        focusFraming = focus
        frameAnalyzer?.requireSelection = framingOpen && focus
        if (!focus) {
            framingMotion.reset()
            framingAdvisor.reset()
        }
        if (focus && imageAnalysis != null) {
            if (subjectSelection == null) resetTracking()
        }
        styleToggle(binding.btnFramingContext, !focus)
        styleToggle(binding.btnFramingSubject, focus)
        binding.btnFramingContext.isSelected = !focus
        binding.btnFramingSubject.isSelected = focus
        renderFraming()
    }

    private fun movingForFraming(nowMs: Long, visualJump: Boolean = false): Boolean {
        if (!framingOpen || !focusFraming || subjectSelection == null) return false
        val angularSpeed = gyroTracker?.angularSpeedAt(SystemClock.elapsedRealtimeNanos()) ?: 0f
        val moving = framingMotion.update(nowMs, angularSpeed, visualJump)
        if (moving) framingAdvisor.reset()
        return moving
    }

    private fun currentFraming(now: Long): FramingProposal? {
        if (!framingOpen || !focusFraming || lockPhase != LockPhase.FOUND ||
            lastDetection?.lock?.patch == null || movingForFraming(now)
        ) {
            return null
        }
        return framingAdvisor.ready(now)
    }

    private fun renderFraming(now: Long = SystemClock.elapsedRealtime()) {
        if (!framingOpen) return
        val proposal = currentFraming(now)
        binding.subjectOverlay.showFramingCrop(proposal?.crop)
        val advice = when {
            !focusFraming -> "保留场景和留白 · 只存原片"
            imageAnalysis == null -> "当前相机仅支持常规拍照 · 只存原片"
            subjectSelection == null -> "点一下你想突出的主体"
            proposal != null -> {
                val before = (proposal.subject.area * 100).roundToInt()
                val after = (proposal.subjectShare * 100).roundToInt()
                "主体占比约 $before% → $after% · 原片和构图副本各一张"
            }
            lockPhase == LockPhase.SEARCHING -> "正在定位点选的主体…"
            lockPhase == LockPhase.BRIDGING -> "正在找回主体 · 裁切提示已暂停"
            lockPhase == LockPhase.LOST -> "主体离开或被遮挡 · 等它回来，或重新点选"
            lastDetection == null || salient == null -> "暂未确认主体 · 可重新点选"
            movingForFraming(now) -> "已锁定主体 · 停稳后查看裁切建议"
            lastDetection?.subject?.let { FramingAdvisor.propose(it) } == null -> "已锁定主体 · 当前适合保留原片"
            else -> "已锁定主体 · 正在确认裁切范围"
        }
        if (binding.framingAdvice.text != advice) binding.framingAdvice.text = advice
    }

    /**
     * 渲染底部评分条。
     *
     * 评分放在控制面板里而不是画面上——画面区域应该全部留给取景。
     */
    private fun renderScoreBar(nowMs: Long = SystemClock.elapsedRealtime()) {
        if (!showScore) {
            binding.scoreBar.visibility = View.GONE
            lastScoreDisplay = null
            return
        }
        val display = scoreFeedback.display(nowMs, measuredLevel(nowMs))
        if (display == lastScoreDisplay) return
        lastScoreDisplay = display
        binding.scoreBar.visibility = View.VISIBLE

        val tierColor = when {
            display.state == ScoreBarFeedback.State.LEVEL_ONLY -> Color.parseColor("#A6F1E1")
            display.state != ScoreBarFeedback.State.SCORED -> Color.parseColor("#B3FFFFFF")
            display.tier == TierIndicator.Tier.EXCELLENT -> Color.parseColor("#3FD6C0")
            display.tier == TierIndicator.Tier.GOOD -> Color.parseColor("#96D26E")
            else -> Color.parseColor("#FFC84C")
        }

        binding.tierLabel.text =
            if (display.state == ScoreBarFeedback.State.LEVEL_ONLY) "水平" else display.tier?.label ?: "—"
        binding.tierLabel.setTextColor(tierColor)

        binding.trendLabel.text = display.trend
        val bars = listOf(binding.barThirds, binding.barSize, binding.barBoundary, binding.barLevel)
        bars.forEachIndexed { index, bar ->
            bar.progress = display.bars[index]
            bar.alpha = if (display.state == ScoreBarFeedback.State.HOLDING) 0.72f else 1f
        }
        binding.scoreAdvice.text = display.message
    }

    private fun measuredLevel(nowMs: Long): Int? {
        val angle = when {
            horizonValid && lastFrameMetricsAtMs >= 0 && nowMs - lastFrameMetricsAtMs in 0..520L ->
                calibratedHorizon
            sensorValid && lastSensorReadingAtMs >= 0 && nowMs - lastSensorReadingAtMs in 0..520L &&
                kotlin.math.abs(lastPitch) < 65f -> lastRoll - calibration.zeroRoll
            else -> return null
        }
        return (CompositionScorer.levelScore(angle, valid = true) * 100f).roundToInt()
    }

    private fun updateHud(m: FrameMetrics) {
        // 水平仪叠加层：只在用户开启时更新（在画面中央画一条代表地平线的线）
        if (showLevel) {
            val levelValid = m.horizonConfidence > 0.2f
            binding.gridOverlay.updateLevel(
                m.horizonAngle - calibration.sensorOffsetDeg,
                levelValid,
                // 传入真实高度：让线画在检测到的位置，而不是永远在画面正中
                m.horizonYRatio
            )
        }

        if (hudVisible) {
            val hOk = m.horizonConfidence > 0.2f
            val vOk = m.verticalConfidence > 0.2f
            binding.hud.text = buildString {
                // 水平仪（权威）：扣掉标定零位后的真实倾斜
                if (sensorValid) {
                    val roll = lastRoll - calibration.zeroRoll
                    val pitch = lastPitch
                    append("水平仪 ").append(signed1(roll)).append("°")
                    if (kotlin.math.abs(roll) <= 0.6f) append("  ✓")
                    append('\n')
                    append("俯仰 ").append(signed1(pitch)).append("°")
                    append('\n')
                } else {
                    append("水平仪 不可用\n")
                }

                // 显著区域（诊断用）
                append("显著区 ").append(if (salient != null) "有" else "无")
                append("  ").append(lastDetectMs).append("ms\n")

                // 陀螺仪跟踪：这是判断"框为什么不抖"的关键数据
                val g = gyroTracker
                if (g == null || !g.available) {
                    append("陀螺仪 不可用（退回纯视觉滤波）\n")
                } else {
                    val shift = subjectPipeline.lastGyroShift
                    append("陀螺仪 ").append(String.format(Locale.US, "%.1f°/s", g.lastAngularSpeed * 57.2958f))
                    if (shift != null) {
                        append(String.format(
                            Locale.US, "  补偿 %.1f%%,%.1f%%",
                            shift.first * 100f, shift.second * 100f
                        ))
                    } else if (subjectPipeline.anchorNanos != null) {
                        append("  补偿 无")
                    }
                    append('\n')
                    val mode = when (subjectPipeline.lastMode) {
                        com.aiaa4435.camera.detect.SubjectStabilizer.Mode.GYRO_ONLY -> "仅陀螺仪"
                        com.aiaa4435.camera.detect.SubjectStabilizer.Mode.FUSED -> "陀螺仪+检测"
                        com.aiaa4435.camera.detect.SubjectStabilizer.Mode.FALLBACK -> "纯视觉"
                        else -> "未跟踪"
                    }
                    append("跟踪 ").append(mode)
                    append(String.format(Locale.US, "  纠正 %.1f%%",
                        subjectPipeline.lastCorrection * 100f))
                    append('\n')
                    arCapability?.let { append(it.summary).append('\n') }
                }

                // 运动检测：这是调手抖阈值的依据
                val disp = motionDetector.lastDisplacement * 100f
                val levelName = when (motionDetector.lastLevel) {
                    MotionDetector.MotionLevel.STILL -> "手抖"
                    MotionDetector.MotionLevel.ADJUSTING -> "微调"
                    MotionDetector.MotionLevel.MOVING -> "移动"
                }
                append(String.format(Locale.US, "位移 %.1f%%  [%s]", disp, levelName))
                if (motionDetector.settled) append(" 停稳")
                append('\n')

                // 阈值参考（方便现场调整）
                append(String.format(
                    Locale.US,
                    "阈值 %.1f%% / %.1f%%\n",
                    motionDetector.jitterThreshold * 100f,
                    motionDetector.movingThreshold * 100f
                ))

                scoreFeedback.lastDisplayedTotal?.let { append("分数 ").append(it).append('\n') }
                if (lastSubjectError != null) append("错误: ").append(lastSubjectError).append('\n')

                // 相机画面检测（受场景影响，仅供参考）
                append("画面线 ").append(signed1(m.horizonAngle - calibration.sensorOffsetDeg)).append("°")
                append(if (hOk) "" else " (无)")
                append('\n')
                append("画面竖 ").append(signed1(m.verticalAngle)).append("°")
                append(if (vOk) "" else " (无)")
                append('\n')
                append("亮度 ").append(m.meanLuma.toInt())
                append("  ").append(m.analyzeMs).append("ms")
                if (!calibration.calibrated) append("\n未校准")
            }
        }

        // 校准模式下，把最新角度喂给靶心（提示文案由传感器回调实时刷新）
        if (calibrating) {
            binding.calibrationOverlay.setTilt(
                lastRoll - calibration.zeroRoll, lastPitch, sensorValid
            )
        }
    }

    /* ==================== 水平仪 + 校准（P2-b2） ==================== */

    private fun setupLevelSensor() {
        // 传感器回调在后台线程，全部转主线程处理，避免 UI 跨线程读写
        sensorLevel.onReading = { r ->
            runOnUiThread {
                lastRoll = r.roll
                lastPitch = r.pitch
                sensorValid = r.valid
                lastSensorReadingAtMs = SystemClock.elapsedRealtime()
                if (showScore && imageAnalysis == null) renderScoreBar(lastSensorReadingAtMs)
                if (calibrating) refreshCalibrationTilt()
            }
        }
        binding.calibrationOverlay.targetX = 0.5f
        binding.calibrationOverlay.targetY = CalibrationOverlay.DEFAULT_TARGET_Y

        binding.btnCalibrate.setOnClickListener { enterCalibration() }
        binding.btnCalibDone.setOnClickListener { finishCalibration() }
        binding.btnCalibCancel.setOnClickListener { exitCalibration() }
        updateCalibrateButton()

        // 最佳构图：点一下显示推荐的取景框，再点一下隐藏
        binding.btnBest.setOnClickListener { toggleBestFrame() }
        binding.btnFraming.setOnClickListener { setFramingOpen(!framingOpen) }
        binding.btnFramingContext.setOnClickListener { chooseFraming(focus = false) }
        binding.btnFramingSubject.setOnClickListener { chooseFraming(focus = true) }

        // 日志查看器：明确的按钮入口（长按 HUD 也保留）
        binding.btnOpenLog.setOnClickListener {
            startActivity(Intent(this, LogActivity::class.java))
        }

        binding.hud.setOnLongClickListener {
            startActivity(Intent(this, LogActivity::class.java))
            true
        }
    }

    /**
     * 切换"最佳构图"显示。
     *
     * 设计取舍：**不常驻显示**。
     * 常驻会变成"AI 一直在指挥你"，用户会失去探索感。
     * 做成按需按钮：用户自己探索，需要建议时才点一下。
     */
    private fun toggleBestFrame() {
        if (framingOpen) setFramingOpen(false)
        bestFrameVisible = !bestFrameVisible

        if (!bestFrameVisible) {
            binding.subjectOverlay.hideBestFrame()
            binding.btnBest.setTextColor(Color.parseColor("#3FD6C0"))
            binding.btnBest.text = "最佳构图"
            return
        }

        val s = salient
        if (s == null || lastDetection == null || !motionDetector.settled) {
            Toast.makeText(this, "对准主体并停稳后再查看建议", Toast.LENGTH_SHORT).show()
            bestFrameVisible = false
            return
        }

        val best = CandidateFrames.generate(s, calibratedHorizon, horizonValid).firstOrNull()
        if (best == null || best.name == "当前") {
            Toast.makeText(this, "暂时没有更好的构图建议", Toast.LENGTH_SHORT).show()
            bestFrameVisible = false
            return
        }

        binding.subjectOverlay.showBestFrame(best)
        binding.btnBest.setTextColor(Color.WHITE)
        binding.btnBest.text = "隐藏建议"

        Toast.makeText(
            this,
            "推荐构图 ${best.score} 分 · 移动手机让画面与青框重合",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun refreshCalibrationTilt() {
        val rollErr = lastRoll - calibration.zeroRoll
        binding.calibrationOverlay.setTilt(rollErr, lastPitch, sensorValid)

        val within = sensorValid &&
            kotlin.math.abs(rollErr) <= 0.6f &&
            kotlin.math.abs(lastPitch) <= 0.6f
        binding.btnCalibDone.isEnabled = sensorValid
        binding.calibHint.text = when {
            !sensorValid -> "这台手机没有重力传感器，无法校准"
            within -> "已对齐 · 点「完成校准」保存"
            else -> String.format(
                Locale.US,
                "画面线 %s° · 竖线 %s° · 还差 %s°",
                signed1(calibratedHorizon),
                signed1(lastFrameMetrics?.verticalAngle ?: 0f),
                signed1(rollErr)
            )
        }
    }

    /**
     * 进入校准：
     *  - 记下此刻相机画面检测到的水平线角度（= 镜头装配偏差）
     *  - 显示靶心，让用户把画面里的水平线压到靶心上
     *  - 水平仪实时显示还差多少度
     */
    private fun enterCalibration() {
        if (framingOpen) setFramingOpen(false)
        binding.btnFraming.visibility = View.GONE
        calibrating = true
        calibEntryHorizon = horizonAngle
        calibEntryValid = horizonValid

        // 进入校准时先把零位清掉，否则显示的是"已经减过旧零位"的数，用户会绕晕
        binding.calibrationOverlay.show = true
        binding.calibrationOverlay.clearCurrentFocus()
        // 主体层让位：校准时画面里只该有校准靶心
        binding.subjectOverlay.show = false
        binding.calibHint.visibility = View.VISIBLE
        binding.btnCalibrate.visibility = View.GONE
        binding.btnCalibDone.visibility = View.VISIBLE
        binding.btnCalibCancel.visibility = View.VISIBLE
        binding.hud.visibility = View.GONE

        refreshCalibrationTilt()
        Toast.makeText(
            this,
            "举起手机，让画面里的水平线压到靶心（黄点→靶心）",
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * 完成校准：
     *  - zeroRoll = 当前传感器 roll（此刻用户认为"正"）
     *  - sensorOffsetDeg = 当前画面水平线角度（镜头装配偏差）
     */
    private fun finishCalibration() {
        if (!sensorValid) {
            Toast.makeText(this, "没有传感器读数，无法校准", Toast.LENGTH_SHORT).show()
            return
        }
        val currentHorizon = when {
            horizonValid -> horizonAngle
            calibEntryValid -> calibEntryHorizon
            else -> calibration.sensorOffsetDeg
        }

        calibration.save(
            zeroRoll = lastRoll,
            sensorOffsetDeg = currentHorizon
        )

        exitCalibration()
        Toast.makeText(
            this,
            String.format(
                Locale.US,
                "已校准：零位 %s° / 镜头 %s°",
                signed1(calibration.zeroRoll),
                signed1(calibration.sensorOffsetDeg)
            ),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun exitCalibration() {
        calibrating = false
        binding.calibrationOverlay.show = false
        binding.subjectOverlay.show = true
        binding.btnFraming.visibility = View.VISIBLE
        binding.calibHint.visibility = View.GONE
        binding.btnCalibrate.visibility = View.VISIBLE
        binding.btnCalibDone.visibility = View.GONE
        binding.btnCalibCancel.visibility = View.GONE
        binding.hud.visibility = if (hudVisible) View.VISIBLE else View.GONE
        // 取消时不动已存数据，只是回到普通拍摄
        lastFrameMetrics = null
        frameAnalyzer?.let { analyzer -> analysisExecutor.execute { analyzer.resetSmoothing() } }
        updateCalibrateButton()
    }

    private fun updateCalibrateButton() {
        binding.btnCalibrate.text =
            if (calibration.calibrated) "重新校准" else "校准水平"
    }

    private fun signed1(v: Float) =
        String.format(Locale.US, "%s%.1f", if (v >= 0) "+" else "", v)

    /* ==================== 相机 ==================== */

    /**
     * 绑定相机流，失败时逐级降级。
     *
     * 教训来自 v16：我同时绑了两条不同分辨率的 ImageAnalysis，
     * 真机直接报 "No supported surface combination is found for camera"，
     * 整个相机都打不开了。
     *
     * 现在改成：先试高分辨率，失败就退到低分辨率，再失败就只绑预览 + 拍照
     * （至少相机能用）。每次降级都记日志，方便排查。
     */
    private fun tryBind(
        provider: ProcessCameraProvider,
        preview: Preview,
        capture: ImageCapture,
        selector: CameraSelector,
        viewPort: ViewPort?,
        generation: Int
    ): Camera? {
        if (viewPort != null) {
            val quickDetector = TappedSubjectDetector()
            val analyzer = FrameAnalyzer(
                mirror = lensFacing == CameraSelector.LENS_FACING_FRONT,
                subjectLock = SubjectLock { frame, point ->
                    val start = SystemClock.elapsedRealtime()
                    LockSeed.select(frame, point, quickDetector).also {
                        if (it != null) Log.i("PhotoTargetLock", "source=QUICK_LOCK elapsed_ms=${SystemClock.elapsedRealtime() - start}")
                    }
                },
                onError = { error ->
                    runOnUiThread {
                        if (generation == cameraGeneration) {
                            lastSubjectError = error.message ?: error.javaClass.simpleName
                            AppLog.e("Analysis", "分析失败: $lastSubjectError")
                        }
                    }
                },
                onFrame = { frame ->
                    runOnUiThread {
                        if (generation == cameraGeneration && previewActive) onAnalyzedFrame(frame)
                    }
                }
            ).also { it.requireSelection = framingOpen && focusFraming }
            for (size in listOf(android.util.Size(640, 480), android.util.Size(320, 240))) {
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .setResolutionSelector(
                        androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                androidx.camera.core.resolutionselector.ResolutionStrategy(
                                    size,
                                    androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                )
                            )
                            .build()
                    )
                    .build()
                val bound = runCatching {
                    val group = UseCaseGroup.Builder()
                        .setViewPort(viewPort)
                        .addUseCase(preview)
                        .addUseCase(capture)
                        .addUseCase(analysis)
                        .build()
                    provider.bindToLifecycle(this, selector, group)
                }.onFailure {
                    provider.unbindAll()
                    AppLog.w("Camera", "分析流 $size 绑定失败: " + it.message)
                }.getOrNull()
                if (bound != null) {
                    cameraUsesRealtimeClock = Camera2CameraInfo.from(bound.cameraInfo)
                        .getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
                        CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
                    frameAnalyzer = analyzer
                    imageAnalysis = analysis
                    analysis.setAnalyzer(analysisExecutor, analyzer)
                    AppLog.i("Camera", "绑定成功，分析流请求 $size")
                    return bound
                }
            }
        }

        AppLog.w("Camera", "改为只绑定预览和拍照")
        return runCatching {
            if (viewPort == null) {
                provider.bindToLifecycle(this, selector, preview, capture)
            } else {
                val group = UseCaseGroup.Builder()
                    .setViewPort(viewPort)
                    .addUseCase(preview)
                    .addUseCase(capture)
                    .build()
                provider.bindToLifecycle(this, selector, group)
            }
        }.onFailure { AppLog.e("Camera", "相机绑定失败: " + it.message) }.getOrNull()
    }

    private fun startCamera() {
        val generation = ++cameraGeneration
        frameAnalyzer?.enabled = false
        imageAnalysis?.clearAnalyzer()
        frameAnalyzer = null
        imageAnalysis = null
        imageCapture = null
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        camera = null
        cameraUsesRealtimeClock = false
        lastFrameMetrics = null
        lastSubjectError = null
        binding.gridOverlay.updateLevel(0f, false)
        resetTracking()
        binding.hud.text = "相机准备中…"

        binding.previewView.doOnLayout {
            if (generation != cameraGeneration || isDestroyed) return@doOnLayout
            val future = ProcessCameraProvider.getInstance(this)
            future.addListener({
                if (generation != cameraGeneration || isDestroyed) return@addListener
                try {
                    val provider = future.get()
                    cameraProvider = provider
                    provider.unbindAll()

                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(binding.previewView.surfaceProvider)
                    }
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setFlashMode(flashMode)
                        .build()
                    val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
                    val bound = tryBind(provider, preview, capture, selector, binding.previewView.viewPort, generation)
                    if (bound == null) {
                        binding.hud.text = "相机启动失败"
                        Toast.makeText(this, "相机启动失败，请重试或换一台设备", Toast.LENGTH_LONG).show()
                        return@addListener
                    }

                    camera = bound
                    imageCapture = capture
                    binding.hud.text = if (imageAnalysis == null) "当前设备仅预览和拍照" else "正在分析画面…"
                    setupZoomRange()
                    setupExposure()
                    binding.focusRing.clear()
                } catch (e: Exception) {
                    binding.hud.text = "相机启动失败"
                    Toast.makeText(this, "打开相机失败：" + e.message, Toast.LENGTH_LONG).show()
                }
            }, ContextCompat.getMainExecutor(this))
        }
    }

    private fun setupZoomRange() {
        val cam = camera ?: return
        analysisZoom = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
        cam.cameraInfo.zoomState.observe(this) { state ->
            if (state == null) return@observe
            if (state.zoomRatio != analysisZoom) {
                analysisZoom = state.zoomRatio
                resetTracking()
            }
            minZoom = state.minZoomRatio
            maxZoom = state.maxZoomRatio
            currentZoom = state.zoomRatio
            updateZoomPresetSelection()
            // MAX 按钮显示实际最大倍数
            binding.btnZoomMax.text = if (maxZoom >= 10) "${maxZoom.toInt()}x" else String.format(Locale.US, "%.0fx", maxZoom)
        }
    }

    private fun setupExposure() {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        val range = state.exposureCompensationRange   // androidx.camera.core.Range<Int>

        val steps = range.upper - range.lower
        if (steps <= 0) {
            binding.exposureBar.isEnabled = false
            binding.exposureLabel.text = "—"
            return
        }

        binding.exposureBar.isEnabled = true
        binding.exposureBar.max = steps
        binding.exposureBar.progress = state.exposureCompensationIndex - range.lower
        binding.exposureLabel.text = formatEv(state.exposureCompensationIndex)

        binding.exposureBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val index = range.lower + progress
                cam.cameraControl.setExposureCompensationIndex(index)
                binding.exposureLabel.text = formatEv(index)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })
    }

    private fun formatEv(index: Int): String =
        if (index == 0) "0" else "${if (index > 0) "+" else ""}$index"

    /* ==================== 按钮 ==================== */

    private fun setupButtons() {
        binding.btnCapture.setOnClickListener { takePhoto() }

        binding.btnFlip.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            currentZoom = 1f
            binding.focusRing.clear()
            startCamera()
        }

        setupSettingsPanel()
    }

    /* ==================== 折叠设置面板 ==================== */

    /**
     * 顶部折叠设置面板。
     *
     * 把闪光灯、网格、三分线、评分、水平仪这些"不是每次都要调"的开关
     * 收进一个面板，收起来后画面只剩取景。
     */
    private fun setupSettingsPanel() {
        binding.btnSettings.setOnClickListener { setSettingsOpen(true) }
        binding.btnSettingsClose.setOnClickListener { setSettingsOpen(false) }

        binding.toggleGrid.setOnClickListener {
            showGrid = !showGrid
            applyGridVisibility()
            styleToggle(binding.toggleGrid, showGrid)
        }
        styleToggle(binding.toggleGrid, showGrid)

        binding.toggleThirds.setOnClickListener {
            showThirds = !showThirds
            applyGridVisibility()
            styleToggle(binding.toggleThirds, showThirds)
        }
        styleToggle(binding.toggleThirds, showThirds)

        binding.toggleScore.setOnClickListener {
            showScore = !showScore
            styleToggle(binding.toggleScore, showScore)
            renderScoreBar()
        }
        styleToggle(binding.toggleScore, showScore)

        binding.toggleLevel.setOnClickListener {
            showLevel = !showLevel
            binding.gridOverlay.showLevel = showLevel
            styleToggle(binding.toggleLevel, showLevel)
        }
        styleToggle(binding.toggleLevel, showLevel)

        binding.flashAuto.setOnClickListener { setFlashMode(ImageCapture.FLASH_MODE_AUTO) }
        binding.flashOn.setOnClickListener { setFlashMode(ImageCapture.FLASH_MODE_ON) }
        binding.flashOff.setOnClickListener { setFlashMode(ImageCapture.FLASH_MODE_OFF) }
        updateFlashButtons()

        binding.btnTeachGood.setOnClickListener { onTeachPreference(liked = true) }
        binding.btnTeachBad.setOnClickListener { onTeachPreference(liked = false) }
        binding.btnPrefReset.setOnClickListener {
            prefLearner.reset()
            prefStore.clear()
            CompositionScorer.setPersonalWeights(null)
            renderPrefStatus()
            clearCompositionFeedback()
            motionDetector.forceNextRefresh()
            scoreMotionDetector.forceNextRefresh()
            Toast.makeText(this, "已忘掉全部偏好", Toast.LENGTH_SHORT).show()
        }
        renderPrefStatus()
    }

    /**
     * 用户告诉系统"这个构图好/不好"——个性化学习的唯一数据来源。
     *
     * ## 为什么反馈按钮放在设置面板里，不放在取景框上
     *
     * 调研里 57% 的人担心"被系统打扰"。如果在取景画面常驻"好/不好"两个按钮，
     * 用户每拍一张都会被要求评价一次，这是负担而不是帮助。
     *
     * 放进设置面板 = 用户主动想教它的时候才教。
     * 代价是反馈量少、学得慢，但这符合"[AIAA4435_实验设计.md]"
     * 里 H3 的要求（不增加认知负荷）。
     *
     * ## 反馈的是什么
     *
     * 反馈的是**当前画面的四个维度得分**，不是"整体好不好看"。
     * 所以系统学到的是"这个人更在意哪一维度"，
     * 而不是"这个人喜欢什么风格"——后者需要图像内容，我们没有也不该有。
     */
    private fun onTeachPreference(liked: Boolean) {
        val s = salient
        if (s == null || lastDetection == null) {
            Toast.makeText(this, "先对准一个主体再评价", Toast.LENGTH_SHORT).show()
            return
        }
        if (!motionDetector.settled || scoreFeedback.interrupted) {
            Toast.makeText(this, "画面还在动，停稳再评价", Toast.LENGTH_SHORT).show()
            return
        }

        val sample = CompositionScorer.score(s, calibratedHorizon, horizonValid)
        val before = CompositionScorer.currentWeights()
        val wasReady = prefLearner.ready
        prefLearner.feedback(sample.features(), liked)
        CompositionScorer.setPersonalWeights(prefLearner.weights)
        prefStore.save(prefLearner)
        renderPrefStatus()

        if (prefLearner.ready) {
            val newScore = CompositionScorer.score(s, calibratedHorizon, horizonValid)
            val nowMs = SystemClock.elapsedRealtime()
            scoreFeedback.reset()
            scoreFeedback.update(newScore, nowMs)
            renderScoreBar(nowMs)
            val msg = if (wasReady) {
                "记住了（" + prefLearner.samples + " 条）"
            } else {
                "开始按你的偏好打分：" + describeShift(before)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        } else {
            val left = PreferenceLearner.MIN_SAMPLES - prefLearner.samples
            Toast.makeText(this, "记住了，再教它 $left 次就开始个性化", Toast.LENGTH_SHORT).show()
        }
    }

    /** 把权重变化翻译成一句人话 */
    private fun describeShift(before: FloatArray): String {
        val now = CompositionScorer.currentWeights()
        val dims = PreferenceLearner.Dim.entries
        var bestI = 0
        var bestDelta = -1f
        for (i in dims.indices) {
            val d = now[i] - before[i]
            if (d > bestDelta) { bestDelta = d; bestI = i }
        }
        val more = if (bestDelta > 0.01f) "更看重「${dims[bestI].label}」" else "偏好已更新"

        var leastI = 0
        var leastDelta = Float.MAX_VALUE
        for (i in dims.indices) {
            val d = now[i] - before[i]
            if (d < leastDelta) { leastDelta = d; leastI = i }
        }
        val less = if (leastDelta < -0.01f) "、少看「${dims[leastI].label}」" else ""
        return more + less
    }

    /** 设置面板里的学习状态文案 */
    private fun renderPrefStatus() {
        val n = prefLearner.samples
        binding.prefStatus.text = when {
            n == 0 -> "还没开始学习 · 点上方按钮告诉它你喜欢什么"
            !prefLearner.ready -> {
                val left = PreferenceLearner.MIN_SAMPLES - n
                "已收集 $n 条 · 再教 $left 次开始个性化"
            }
            else -> {
                val w = CompositionScorer.currentWeights()
                val dims = PreferenceLearner.Dim.entries
                var bestI = 0
                for (i in dims.indices) if (w[i] > w[bestI]) bestI = i
                "$n 条 · 最看重「${dims[bestI].label}」${(w[bestI] * 100).toInt()}%"
            }
        }
        binding.btnPrefReset.isEnabled = n > 0 || CompositionScorer.personalized
    }

    /** 网格和三分线共用一组线，任一开启就显示 */
    private fun applyGridVisibility() {
        binding.gridOverlay.showGrid = showGrid || showThirds
    }

    private fun setFlashMode(mode: Int) {
        flashMode = mode
        imageCapture?.flashMode = mode
        updateFlashButtons()
    }

    private fun updateFlashButtons() {
        styleToggle(binding.flashAuto, flashMode == ImageCapture.FLASH_MODE_AUTO)
        styleToggle(binding.flashOn, flashMode == ImageCapture.FLASH_MODE_ON)
        styleToggle(binding.flashOff, flashMode == ImageCapture.FLASH_MODE_OFF)
    }

    /** 开关按钮的选中/未选中样式 */
    private fun styleToggle(btn: android.widget.Button, on: Boolean) {
        btn.setBackgroundResource(
            if (on) R.drawable.bg_toggle_on else R.drawable.bg_toggle_off
        )
        btn.setTextColor(if (on) Color.parseColor("#1A1A1A") else Color.WHITE)
    }

    /** 打开/关闭设置面板，带淡入动画 */
    private fun setSettingsOpen(open: Boolean) {
        if (open && framingOpen) setFramingOpen(false)
        val panel = binding.settingsPanel
        if (open) {
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.animate().alpha(1f).setDuration(150).start()
        } else {
            panel.animate().alpha(0f).setDuration(120).withEndAction {
                panel.visibility = View.GONE
            }.start()
        }
    }

    /* ==================== 拍照 ==================== */

    private fun takePhoto() {
        val capture = imageCapture ?: return
        if (captureInProgress) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            legacyPhotoPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        captureInProgress = true

        val wantsFramedCopy = framingOpen && focusFraming
        val proposal = currentFraming(SystemClock.elapsedRealtime())
        val selectedPatch = lastDetection?.lock?.patch
        val viewAspect = binding.previewView.width.toFloat() / binding.previewView.height.coerceAtLeast(1)

        // 快门动画
        binding.flashOverlay.animate().alpha(0.72f).setDuration(55).withEndAction {
            binding.flashOverlay.animate().alpha(0f).setDuration(190).start()
        }.start()

        val name = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AIPhoto")
            }
        }

        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).setMetadata(ImageCapture.Metadata().apply {
            isReversedHorizontal = lensFacing == CameraSelector.LENS_FACING_FRONT
        }).build()

        capture.takePicture(
            options,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    val original = output.savedUri
                    if (original != null) {
                        runCatching { photoStore.captureSummary(original) }.getOrNull()
                            ?.let { AppLog.i("Capture", "原片 $it") }
                    }
                    val copy = if (original != null && proposal != null && selectedPatch != null && viewAspect > 0f) {
                        runCatching {
                            photoStore.saveCopy(original, "IMG_${name}_构图.jpg", proposal, selectedPatch, viewAspect)
                        }.onFailure { AppLog.e("Framing", "构图副本保存失败: " + it.message) }.getOrNull()
                    } else {
                        null
                    }
                    val thumbnail = original?.let { runCatching { photoStore.thumbnail(it) }.getOrNull() }
                    runOnUiThread {
                        captureInProgress = false
                        if (isDestroyed) return@runOnUiThread
                        if (original != null) showThumbnail(original, thumbnail, copy)
                        if (wantsFramedCopy && original != null) {
                            val message = if (copy != null) {
                                "已存两张 · 点缩略图看原片，长按看构图"
                            } else {
                                "已保存原片 · 未生成构图副本"
                            }
                            Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        captureInProgress = false
                        if (isDestroyed) return@runOnUiThread
                        Toast.makeText(this@MainActivity, "保存失败：${exception.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    private fun showThumbnail(original: Uri, bitmap: Bitmap?, compositionCopy: Uri?) {
        try {
            binding.thumb.setImageBitmap(bitmap)
            binding.thumb.visibility = if (bitmap == null) View.INVISIBLE else View.VISIBLE
            binding.thumb.contentDescription = if (compositionCopy == null) "查看原片" else "点按查看原片，长按查看构图副本"
            binding.thumb.setOnClickListener { openSavedPhoto(original) }
            binding.thumb.setOnLongClickListener(compositionCopy?.let { uri ->
                View.OnLongClickListener {
                    openSavedPhoto(uri)
                    true
                }
            })
            binding.thumb.isLongClickable = compositionCopy != null
        } catch (e: Exception) {
            // 缩略图失败不影响主流程
        }
    }

    private fun openSavedPhoto(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
    }

    override fun onResume() {
        super.onResume()
        previewActive = true
        sensorLevel.start()
        gyroTracker?.start()
        startFrameLoop()
    }

    override fun onPause() {
        previewActive = false
        stopFrameLoop()
        sensorLevel.stop()
        gyroTracker?.stop()
        resetTracking()
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopFrameLoop()
        gyroTracker?.stop()
        gyroTracker = null
        sensorLevel.stop()
        sensorLevel.onReading = null
        cameraGeneration++
        frameAnalyzer?.enabled = false
        imageAnalysis?.clearAnalyzer()
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
        analysisExecutor.shutdown()
    }
}
