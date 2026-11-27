package com.aiaa4435.camera

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * 检测这台设备是否具备「测距仪级别」的 6DoF 跟踪能力。
 *
 * ## 为什么需要它
 *
 * 我们现在的方案是**陀螺仪补偿**：能压住转动抖动，压不住平移抖动
 * （走路上下颠、侧向移动）。iPhone 测距仪用的是 VIO/ARKit，
 * 视觉 + IMU 融合，两类抖动都能压住。
 *
 * Android 上对应的是 ARCore。但：
 *  - 不是所有设备都支持（需要 CamcorderProfile、传感器质量、认证）
 *  - 需要额外依赖（约 10MB）
 *
 * 所以先检测、再决定。**检测这一步不需要任何依赖** ——
 * 只查两个东西：系统里有没有 ARCore 服务、设备在不在官方支持列表里。
 *
 * ## 判断依据
 *
 * 1. 系统是否安装了 `com.google.ar.core`（ARCore 服务）
 * 2. 设备型号是否在 ARCore 官方支持列表里
 *
 * 官方支持列表是 Google 维护的在线列表，这里**离线无法完整判断**。
 * 所以采用保守策略：
 *  - 没装 ARCore → 肯定不支持
 *  - 装了 ARCore → 大概率支持（不确定就按支持处理，运行时 ARCore 自己会拒绝）
 */
object ArCoreCapability {

    private const val TAG = "ArCore"
    private const val ARCORE_PACKAGE = "com.google.ar.core"

    data class Capability(
        /** 系统里是否装了 ARCore 服务 */
        val serviceInstalled: Boolean,
        /** 设备是否声明支持 AR（Play Store 的 AR 特性标记） */
        val deviceArDeclared: Boolean,
        /** 综合判断：值得尝试接 ARCore */
        val worthTrying: Boolean,
        /** 给用户/HUD 看的一句话 */
        val summary: String
    )

    fun check(context: Context): Capability {
        val pm = context.packageManager

        val serviceInstalled = try {
            pm.getPackageInfo(ARCORE_PACKAGE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }

        // Play Store 的 AR 特性标记：设备厂商在 build.prop 里声明
        val deviceArDeclared = pm.hasSystemFeature("android.hardware.camera.ar")

        val worthTrying = serviceInstalled || deviceArDeclared

        val summary = when {
            serviceInstalled && deviceArDeclared ->
                "已装 ARCore 且设备声明支持 AR —— 可用 6DoF 跟踪"
            serviceInstalled ->
                "已装 ARCore 服务，设备未声明 AR —— 可尝试但可能被拒"
            deviceArDeclared ->
                "设备声明支持 AR，但未装 ARCore 服务 —— 装 ARCore 后可用"
            else ->
                "不支持 ARCore —— 用陀螺仪补偿（平移抖动无法消除）"
        }

        Log.i(TAG, "service=$serviceInstalled declared=$deviceArDeclared -> $summary")

        return Capability(serviceInstalled, deviceArDeclared, worthTrying, summary)
    }
}
