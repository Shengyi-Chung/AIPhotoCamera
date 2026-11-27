package com.aiaa4435.camera.detect

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.tan

/**
 * 用陀螺仪把「画面里的点」钉在「真实物体」上。
 *
 * ## 问题：框为什么抖
 *
 * 现在每一帧都独立跑显著性检测，得到一个归一化坐标。
 * **抖动来自坐标系本身**：手一抖，物体在画面里的像素位置就变了，
 * 检测结果跟着变，框就抖。再做多少滤波也只是"把抖动抹平"，
 * 而不是"知道它本来该在哪"。
 *
 * ## iPhone 测距仪为什么纹丝不动
 *
 * 它根本不在画面坐标系里跟踪：
 *
 * ```
 * 物体 → 世界坐标 P_world（测一次，之后不变）
 * 每帧：p_screen = Projection(相机位姿) · P_world
 * ```
 *
 * 相机转多少，投影就反向补偿多少，抖动天然抵消。
 * 相机位姿来自 VIO（视觉 + IMU 融合）—— 这是 ARKit / ARCore 的能力。
 *
 * ## 我们能做的近似
 *
 * 拿不到完整 VIO，但**手抖的主要成分是转动**（绕手腕），
 * 而转动恰好是陀螺仪最擅长测的。所以：
 *
 * ```
 * 基准时刻的框位置 x0
 * 两帧之间陀螺仪积分得到 ΔRotation
 * 用 ΔRotation 把 x0 投影到当前帧 → x_predicted
 * ```
 *
 * x_predicted 就是「如果物体真的没动，它现在应该在画面的哪」。
 * 用它去约束检测结果，抖动就被物理规律压掉了。
 *
 * ## 局限（必须诚实）
 *
 * 1. **平移测不到**：走路上下颠、侧向移动补偿不了，那是 ARCore 的活。
 * 2. **积分会漂**：手机陀螺仪有零偏。所以每来一个新检测结果就把基准重置，
 *    不让误差累积 —— 这是本类最关键的一处设计。
 * 3. **需要焦距**：角度变化换算成像素位移要焦距。拿不到真实内参时用 FOV 估算。
 */
class GyroTracker(context: Context) : SensorEventListener {

    /** 水平视场角（度）。拿不到相机内参时用它估算焦距 */
    @Volatile var fovX: Float = 65f

    /** 垂直视场角（度） */
    @Volatile var fovY: Float = 40f

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroscope: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    /** 陀螺仪是否可用（很多低端机没有或数据太差） */
    val available: Boolean get() = gyroscope != null

    fun start() {
        gyroscope ?: return
        sm.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    // ---------------- 积分状态 ----------------

    /** 累计转角（弧度），绕 x（俯仰）/ y（偏航）/ z（翻滚） */
    @Volatile private var accX = 0f
    @Volatile private var accY = 0f
    @Volatile private var accZ = 0f

    /** 基准时刻的累计值 */
    private var baseX = 0f
    private var baseY = 0f
    private var baseZ = 0f

    @Volatile private var lastGyroMs = -1L

    /** 最近一次角速度模长（rad/s），调试/HUD 用 */
    @Volatile var lastAngularSpeed = 0f
        private set

    /** 当前积分是否被"甩飞"过（角速度过大） */
    @Volatile var saturated = false
        private set

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        if (event.values.size < 3) return

        // event.timestamp 是纳秒，与本类用的 elapsedRealtime 同基准
        val now = event.timestamp / 1_000_000L

        val wx = event.values[0]
        val wy = event.values[1]
        val wz = event.values[2]
        val w = kotlin.math.sqrt(wx * wx + wy * wy + wz * wz)
        lastAngularSpeed = w

        // 甩动手机：不积分，直接把基准挪到当前，避免把框甩飞
        if (w > MAX_TRACKABLE_SPEED) {
            saturated = true
            baseX = accX; baseY = accY; baseZ = accZ
            lastGyroMs = now
            return
        }
        saturated = false

        if (lastGyroMs < 0L) {
            lastGyroMs = now
            return
        }
        val dt = (now - lastGyroMs) / 1000f
        lastGyroMs = now
        // dt 异常（时间戳乱序 / 卡顿）跳过，宁可少积一帧也不要错积
        if (dt <= 0f || dt > 0.2f) return

        // 每帧直接积分。低频漂移由「新检测到来即重置基准」来消除，
        // 所以这里不需要额外的低通 —— 加了反而让真实转动跟得慢。
        accX += wx * dt
        accY += wy * dt
        accZ += wz * dt
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /**
     * 把积分基准设到「现在」。
     *
     * 每次显著性检测拿到新结果后调用：以那一帧为新的零点，
     * 之后算出的补偿量就是「相对最新检测」的变化。
     * 这一步同时消除了陀螺仪积分漂移 —— 漂移只在短短几百毫秒内累积。
     */
    fun markBase() {
        baseX = accX; baseY = accY; baseZ = accZ
    }

    /** 从基准到现在的累计转角（弧度） */
    fun rotationSinceBase(): FloatArray =
        floatArrayOf(accX - baseX, accY - baseY, accZ - baseZ)

    /**
     * 把基准时刻的一个归一化点，预测到当前帧应该在哪。
     *
     * ## 推导
     *
     * 相机绕 y 轴（偏航）转 Δy 时，画面里的物体向反方向移动。
     * 归一化坐标下位移 ≈ -Δy / (2·tan(fovX/2))。
     *
     * 手抖是小角度，tan θ ≈ θ，所以：
     * ```
     * dx = -Δy / (2·tan(fovX/2))
     * dy = +Δx / (2·tan(fovY/2))     ← 屏幕 y 向下，符号相反
     * ```
     *
     * @return (dx, dy) 归一化位移；陀螺仪不可用时返回 null
     */
    fun predictedShift(): Pair<Float, Float>? {
        if (!available) return null

        val r = rotationSinceBase()
        val tanHalfX = tan(Math.toRadians((fovX / 2f).toDouble())).toFloat()
        val tanHalfY = tan(Math.toRadians((fovY / 2f).toDouble())).toFloat()
        if (tanHalfX <= 1e-4f || tanHalfY <= 1e-4f) return null

        val dx = -r[1] / (2f * tanHalfX)
        val dy = r[0] / (2f * tanHalfY)

        // 单次补偿超过半屏 = 肯定不是手抖，是场景变了
        if (kotlin.math.abs(dx) > 0.5f || kotlin.math.abs(dy) > 0.5f) return null

        return dx to dy
    }

    /** 重置全部状态（切镜头 / 校准时） */
    fun reset() {
        accX = 0f; accY = 0f; accZ = 0f
        baseX = 0f; baseY = 0f; baseZ = 0f
        lastGyroMs = -1L
        lastAngularSpeed = 0f
        saturated = false
    }

    private companion object {
        /** 超过这个角速度（rad/s）视为甩动，不积分。5 rad/s ≈ 286°/s */
        const val MAX_TRACKABLE_SPEED = 5f
    }
}
