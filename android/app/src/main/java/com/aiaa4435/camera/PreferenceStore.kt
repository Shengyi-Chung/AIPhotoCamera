package com.aiaa4435.camera

import android.content.Context
import com.aiaa4435.camera.detect.PreferenceLearner

/**
 * 个性化偏好学习的持久化。
 *
 * 只存 7 个浮点数（4 个权重 + 偏置 + 样本数 + 点赞数），
 * 不存任何图像、不存任何用户身份信息。
 * 卸载 App 即全部消失——这是刻意的：调研里 54% 的人担心隐私。
 */
class PreferenceStore(context: Context) {

    private val prefs = context.getSharedPreferences("preference", Context.MODE_PRIVATE)

    /** 从磁盘恢复出的学习器 */
    fun load(learner: PreferenceLearner) {
        val s = prefs.getString(KEY_STATE, null) ?: return
        val parts = s.split(',')
        if (parts.size < 7) return
        val data = FloatArray(7)
        for (i in 0 until 7) {
            // 单个字段写坏不算灾难：整份丢掉重学即可
            data[i] = parts[i].toFloatOrNull() ?: return
        }
        learner.restore(data)
    }

    fun save(learner: PreferenceLearner) {
        val d = learner.serialize()
        val sb = StringBuilder()
        for (i in d.indices) {
            if (i > 0) sb.append(',')
            sb.append(d[i])
        }
        prefs.edit().putString(KEY_STATE, sb.toString()).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val KEY_STATE = "p_module_state"
    }
}
