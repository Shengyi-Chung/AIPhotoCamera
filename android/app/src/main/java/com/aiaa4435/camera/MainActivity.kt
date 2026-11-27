package com.aiaa4435.camera

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.aiaa4435.camera.databinding.ActivityMainBinding
import com.aiaa4435.camera.detect.CandidateFrames
import com.aiaa4435.camera.detect.CompositionScorer
import com.aiaa4435.camera.detect.FrameAnalyzer
import com.aiaa4435.camera.detect.FrameMetrics
import com.aiaa4435.camera.detect.GyroTracker
import com.aiaa4435.camera.detect.MotionDetector
import com.aiaa4435.camera.detect.PreferenceLearner
import com.aiaa4435.camera.detect.ScoreSmoother
import com.aiaa4435.camera.detect.Subject
import com.aiaa4435.camera.detect.SubjectPipeline
import com.aiaa4435.camera.detect.TierIndicator
import com.aiaa4435.camera.log.AppLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var analysisExecutor: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null

    // P2-a：帧分析
    private val frameAnalyzer = FrameAnalyzer()
    private var hudVisible = true
    private var perfVisible = false

    // P3：显著区域检测 + 构图评分
    private val subjectPipeline = SubjectPipeline()
    /** 当前显著区域（AI 认为的视觉焦点） */
    private var salient: Subject? = null
    /** 当前构图得分 */
    private var score: CompositionScorer.Score? = null
    /** 最近一次检测耗时 */
    private var lastDetectMs = 0L
    /** 检测错误信息 */
    private var lastSubjectError: String? = null
    /** 分数平滑器：抑制分数快速跳动 */
    private val scoreSmoother = ScoreSmoother()
    /** 运动检测：区分手抖 / 微调 / 真实移动，决定何时更新分数 */
    private val motionDetector = MotionDetector()
    /** 档位 + 趋势指示器 */
    private val tierIndicator = TierIndicator()
    /** 最佳构图当前是否显示 */
    private var bestFrameVisible = false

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

    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector

    private var lastSavedUri: Uri? = null

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else Toast.makeText(this, "需要相机权限才能拍照", Toast.LENGTH_LONG).show()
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

    // P5：陀螺仪跟踪（框钉在物体上，不抖）
    private var gyroTracker: GyroTracker? = null
    private var frameLoopRunning = false
    private var arCapability: ArCoreCapability.Capability? = null

    /**
     * 每帧（约 60Hz）推进一次框的位置。
     *
     * ## 为什么需要这个循环
     *
     * 显著性检测大约 10~20Hz，而屏幕刷新 60Hz。
     * 如果只在检测帧更新框，两帧之间框是**冻结**的，然后突然跳一下 —— 这就是抖。
     *
     * 现在每帧读陀螺仪积分、把框刚性平移过去：
     * 手机转多少，框就反向补多少，**框在真实物体上钉住**。
     *
     * 用的是 `Choreographer`，和屏幕刷新同步，不会撕裂。
     */
    private fun startFrameLoop() {
        if (frameLoopRunning) return
        frameLoopRunning = true

        val choreographer = android.view.Choreographer.getInstance()
        val callback = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!frameLoopRunning) return

                val moved = subjectPipeline.tick()
                if (moved != null) {
                    binding.subjectOverlay.update(moved)
                    salient = moved
                }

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
        frameAnalyzer.onMetrics = { m ->
            lastFrameMetrics = m
            applyFrameAspect()          // 首帧拿到真实尺寸后就校准映射
            runOnUiThread { updateHud(m) }
        }

        // 显著区域检测结果
        subjectPipeline.onSalient = { s, ms ->
            runOnUiThread { onSalientResult(s, ms) }
        }
        subjectPipeline.onError = { msg ->
            runOnUiThread {
                lastSubjectError = msg
                AppLog.e("Saliency", "检测失败: $msg")
            }
        }

        // 单条分析流：显著性检测先跑，几何检测用剩下的时间
        frameAnalyzer.frameTap = { image, onDone ->
            subjectPipeline.submit(image, onDone)
        }

        // 陀螺仪跟踪：让框在两次检测之间也按物理规律移动（这是"不抖"的关键）
        gyroTracker = GyroTracker(this).also { it.start() }
        subjectPipeline.gyro = gyroTracker
        startFrameLoop()

        // 查这台机器有没有做"测距仪级"跟踪的硬件基础（只查，不改行为）
        val cap = ArCoreCapability.check(this)
        arCapability = cap
        AppLog.i("ArCore", cap.summary)

        binding.hud.setOnClickListener {
            hudVisible = !hudVisible
            binding.hud.visibility = if (hudVisible) View.VISIBLE else View.GONE
        }
    }

    /**
     * 显著区域检测结果 → 更新画面和分数。
     *
     * ## 更新策略
     *
     * 不是每帧都刷新分数——那样数字每 50ms 跳一次，用户根本读不清。
     * 而是：
     *  1. [motionDetector] 判断用户是"手抖 / 微调 / 移动"
     *  2. **只在停稳时**计算并更新分数
     *  3. 移动中显示 `—` + "移动中…"
     *
     * 这样数字变化频率从 20Hz 降到"每次停稳 1 次"。
     */
    private fun onSalientResult(s: Subject?, ms: Long) {
        salient = s
        lastDetectMs = ms

        val hValid = frameAnalyzer.horizonConfidence > 0.2f
        val hAngle = frameAnalyzer.horizonAngle - calibration.sensorOffsetDeg

        // 1. 更新运动状态（手抖 / 微调 / 移动）
        val level = motionDetector.update(s?.cx, s?.cy)
        val moving = level == MotionDetector.MotionLevel.MOVING

        // 2. 框的刷新交给帧循环（startFrameLoop → subjectPipeline.tick）。
        //
        //    这里**不再**直接 update(s)：s 已经是稳定器的输出（融合了陀螺仪预测），
        //    但下一个 UI 帧 tick() 会立刻把它再推进一次，重复更新只会让画面闪。
        //    只有当帧循环没跑起来（比如后台恢复的瞬间）时才在这里兜底更新。
        if (!frameLoopRunning) {
            binding.subjectOverlay.update(s)
        }

        // 3. 只有停稳且到达刷新间隔，才算新分数
        if (motionDetector.shouldRefresh()) {
            val raw = CompositionScorer.score(s, hAngle, hValid)
            val changed = scoreSmoother.push(raw.total)
            score = raw

            if (changed) {
                tierIndicator.push(scoreSmoother.display)
                renderScoreBar(s, raw, moving = false)
            } else if (s == null) {
                renderScoreBar(null, null, moving = false)
            }
        } else if (!motionDetector.settled) {
            // 移动中：档位显示 —，进度条保持灰色
            renderScoreBar(s, score, moving = true)
        }

        // 4. 最佳构图框跟随更新
        if (bestFrameVisible) {
            val best = CandidateFrames.generate(s, hAngle).firstOrNull()
            binding.subjectOverlay.showBestFrame(best)
        }
    }

    /**
     * 渲染底部评分条。
     *
     * 评分放在控制面板里而不是画面上——画面区域应该全部留给取景。
     */
    private fun renderScoreBar(
        s: Subject?,
        sc: CompositionScorer.Score?,
        moving: Boolean
    ) {
        if (!showScore) {
            binding.scoreBar.visibility = View.GONE
            return
        }
        binding.scoreBar.visibility = View.VISIBLE

        // 档位文字
        val tierColor = when {
            s == null || moving -> Color.parseColor("#66FFFFFF")
            tierIndicator.tier == TierIndicator.Tier.EXCELLENT -> Color.parseColor("#3FD6C0")
            tierIndicator.tier == TierIndicator.Tier.GOOD -> Color.parseColor("#96D26E")
            else -> Color.parseColor("#FFC84C")
        }

        binding.tierLabel.text = when {
            s == null -> "—"
            moving -> "—"
            tierIndicator.tier != null -> tierIndicator.tier!!.label
            else -> "—"
        }
        binding.tierLabel.setTextColor(tierColor)

        // 趋势
        val showTrend = !moving && s != null && tierIndicator.isTrendVisible()
        binding.trendLabel.text = if (showTrend) tierIndicator.trendSymbol() else ""

        // 四条进度条
        val values = if (s == null || moving || sc == null) {
            floatArrayOf(0f, 0f, 0f, 0f)
        } else {
            floatArrayOf(sc.thirds, sc.size, sc.boundary, sc.level)
        }
        val bars = listOf(binding.barThirds, binding.barSize, binding.barBoundary, binding.barLevel)
        for (i in bars.indices) {
            bars[i].progress = (values[i] * 100).toInt()
        }

        // 建议文字
        binding.scoreAdvice.text = when {
            s == null -> "对准物体"
            moving -> "移动中…"
            sc != null -> sc.advice
            else -> ""
        }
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
                    } else if (subjectPipeline.stabilizer.tracking) {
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
                        subjectPipeline.stabilizer.lastCorrection * 100f))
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

                score?.let { append("分数 ").append(it.total).append('\n') }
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
        bestFrameVisible = !bestFrameVisible

        if (!bestFrameVisible) {
            binding.subjectOverlay.hideBestFrame()
            binding.btnBest.setTextColor(Color.parseColor("#3FD6C0"))
            binding.btnBest.text = "最佳构图"
            return
        }

        val s = salient
        if (s == null) {
            Toast.makeText(this, "先对准一个物体", Toast.LENGTH_SHORT).show()
            bestFrameVisible = false
            return
        }

        val hAngle = frameAnalyzer.horizonAngle - calibration.sensorOffsetDeg
        val best = CandidateFrames.generate(s, hAngle).firstOrNull()
        if (best == null) {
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
                signed1(frameAnalyzer.horizonAngle - calibration.sensorOffsetDeg),
                signed1(frameAnalyzer.verticalAngle),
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
        calibrating = true
        calibEntryHorizon = frameAnalyzer.horizonAngle
        calibEntryValid = frameAnalyzer.horizonConfidence > 0.2f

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
        val currentHorizon = if (frameAnalyzer.horizonConfidence > 0.2f)
            frameAnalyzer.horizonAngle else calibEntryHorizon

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
        binding.calibHint.visibility = View.GONE
        binding.btnCalibrate.visibility = View.VISIBLE
        binding.btnCalibDone.visibility = View.GONE
        binding.btnCalibCancel.visibility = View.GONE
        binding.hud.visibility = if (hudVisible) View.VISIBLE else View.GONE
        // 取消时不动已存数据，只是回到普通拍摄
        frameAnalyzer.resetSmoothing()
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
    private fun tryBind(preview: Preview, capture: ImageCapture, selector: CameraSelector): Boolean {
        val provider = cameraProvider ?: return false

        // 第 1 档：640×480 分析流。
        // 为什么不再用 1280×720：EfficientDet 的输入尺寸固定（Lite0 约 320×320），
        // 喂更大的图只会让预处理变慢，框并不会更准。这是上一版的错误假设。
        var ok = attemptBind(provider, selector, preview, capture, 640, 480)
        if (ok) return true

        // 第 2 档：320×240（更低，保证能跑）
        AppLog.w("Camera", "640x480 绑定失败，降级到 320x240")
        ok = attemptBind(provider, selector, preview, capture, 320, 240)
        if (ok) return true

        // 第 3 档：不绑分析流，至少能预览和拍照
        AppLog.e("Camera", "分析流均绑定失败，改为只绑定预览+拍照")
        return runCatching {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, capture)
            true
        }.getOrElse {
            AppLog.e("Camera", "彻底绑定失败: ${it.message}")
            false
        }
    }

    private fun attemptBind(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        preview: Preview,
        capture: ImageCapture,
        w: Int, h: Int
    ): Boolean = runCatching {
        provider.unbindAll()

        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .setResolutionSelector(
                androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        androidx.camera.core.resolutionselector.ResolutionStrategy(
                            android.util.Size(w, h),
                            androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
            )
            .build()
            .also { it.setAnalyzer(analysisExecutor, frameAnalyzer) }

        camera = provider.bindToLifecycle(this, selector, preview, capture, analysis)
        imageAnalysis = analysis
        AppLog.i("Camera", "绑定成功 ${w}x${h}")
        true
    }.getOrElse {
        AppLog.w("Camera", "${w}x${h} 绑定失败: ${it.message}")
        false
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.previewView.surfaceProvider)
                }

                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(flashMode)
                    .build()
                imageCapture = capture

                // 分析流的构建与绑定都在 tryBind 里完成（含降级逻辑），
                // 这里只负责预览和拍照。

                val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

                // 绑定失败时自动降级重试，避免"相机完全打不开"
                val bound = tryBind(preview, capture, selector)
                if (!bound) {
                    Toast.makeText(
                        this,
                        "相机启动失败，请重试或换一台设备",
                        Toast.LENGTH_LONG
                    ).show()
                    return@addListener
                }

                setupZoomRange()
                setupExposure()
                binding.focusRing.clear()
                applyFrameAspect()
            } catch (e: Exception) {
                Toast.makeText(this, "打开相机失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * 把分析流的真实宽高比告诉叠加层。
     *
     * ## 为什么必须做
     *
     * PreviewView 是 `fillCenter`：相机画面被等比放大填满整个 View，超出部分裁掉。
     * 而 SubjectOverlay / GridOverlay 拿到的坐标是相对**完整分析帧**归一化的。
     *
     * 两者纵横比不同时（本机典型情况：4:3 帧 vs 约 9:20 的竖屏），
     * 直接乘 View 宽高去画，框会横向拉伸并且越靠边偏移越大——
     * 实拍表现就是"框和物体对不上，手机一转更明显"。
     *
     * 拿到真实宽高比后，[PreviewMapping] 能算出可见区域并做正确映射。
     */
    private fun applyFrameAspect() {
        // 优先用分析帧的真实尺寸；拿不到就按 4:3 兜底
        val m = lastFrameMetrics
        val aspect = if (m != null && m.analysisW > 0 && m.analysisH > 0) {
            // 注意：rotation 90/270 时画面是转过的，宽高要交换
            if (m.rotation == 90 || m.rotation == 270) {
                m.analysisH.toFloat() / m.analysisW.toFloat()
            } else {
                m.analysisW.toFloat() / m.analysisH.toFloat()
            }
        } else {
            4f / 3f
        }
        binding.subjectOverlay.frameAspect = aspect
        binding.gridOverlay.frameAspect = aspect
    }

    private fun setupZoomRange() {
        val cam = camera ?: return
        cam.cameraInfo.zoomState.observe(this) { state ->
            if (state == null) return@observe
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
            binding.subjectOverlay.clear()
            salient = null
            score = null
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
            renderScoreBar(salient, score, moving = false)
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
            score = salient?.let {
                CompositionScorer.score(
                    it,
                    frameAnalyzer.horizonAngle - calibration.sensorOffsetDeg,
                    frameAnalyzer.horizonConfidence > 0.2f
                )
            }
            renderScoreBar(salient, score, moving = false)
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
        val sc = score
        if (s == null || sc == null) {
            Toast.makeText(this, "先对准一个主体再评价", Toast.LENGTH_SHORT).show()
            return
        }
        // 移动中分数不可信，此时的教学样本会污染模型
        if (!motionDetector.settled) {
            Toast.makeText(this, "画面还在动，停稳再评价", Toast.LENGTH_SHORT).show()
            return
        }

        val before = CompositionScorer.currentWeights().copyOf()
        prefLearner.feedback(floatArrayOf(sc.thirds, sc.size, sc.boundary, sc.level), liked)

        // 样本数跨过门槛时，教学才真正开始生效
        val wasReady = CompositionScorer.personalized
        prefLearner.feedback(floatArrayOf(sc.thirds, sc.size, sc.boundary, sc.level), liked)
        CompositionScorer.setPersonalWeights(prefLearner.weights)
        val becameReady = !wasReady && prefLearner.ready
        prefStore.save(prefLearner)

        renderPrefStatus()

        if (becameReady) {
            // 权重变了 → 立刻按新权重重算当前分数，让用户看到"它变了"
            val newScore = CompositionScorer.score(
                s,
                frameAnalyzer.horizonAngle - calibration.sensorOffsetDeg,
                frameAnalyzer.horizonConfidence > 0.2f
            )
            score = newScore
            renderScoreBar(s, newScore, moving = false)

            val msg = describeShift(before)
            Toast.makeText(
                this,
                "开始按你的偏好打分：$msg",
                Toast.LENGTH_LONG
            ).show()
        } else if (prefLearner.ready) {
            val newScore = CompositionScorer.score(
                s,
                frameAnalyzer.horizonAngle - calibration.sensorOffsetDeg,
                frameAnalyzer.horizonConfidence > 0.2f
            )
            score = newScore
            renderScoreBar(s, newScore, moving = false)
            Toast.makeText(this, "记住了（${prefLearner.samples} 条）", Toast.LENGTH_SHORT).show()
        } else {
            val left = PreferenceLearner.MIN_SAMPLES - prefLearner.samples
            Toast.makeText(
                this,
                "记住了，再教它 $left 次就开始个性化",
                Toast.LENGTH_SHORT
            ).show()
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

        // 快门动画
        binding.flashOverlay.animate().alpha(0.72f).setDuration(55).withEndAction {
            binding.flashOverlay.animate().alpha(0f).setDuration(190).start()
        }.start()

        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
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
        ).build()

        capture.takePicture(
            options,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    lastSavedUri = output.savedUri
                    runOnUiThread {
                        output.savedUri?.let { showThumbnail(it) }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "保存失败：${exception.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    private fun showThumbnail(uri: Uri) {
        try {
            val bmp = contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it)
            }
            if (bmp != null) {
                binding.thumb.setImageBitmap(bmp)
                binding.thumb.visibility = View.VISIBLE
            }
            binding.thumb.setOnClickListener {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try { startActivity(intent) } catch (e: Exception) { /* 无图库 App */ }
            }
        } catch (e: Exception) {
            // 缩略图失败不影响主流程
        }
    }

    override fun onResume() {
        super.onResume()
        sensorLevel.start()
    }

    override fun onPause() {
        super.onPause()
        sensorLevel.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopFrameLoop()
        gyroTracker?.stop()
        gyroTracker = null
        sensorLevel.stop()
        sensorLevel.onReading = null
        frameAnalyzer.onMetrics = null
        frameAnalyzer.frameTap = null
        subjectPipeline.onSalient = null
        subjectPipeline.close()
        cameraExecutor.shutdown()
        analysisExecutor.shutdown()
    }
}
