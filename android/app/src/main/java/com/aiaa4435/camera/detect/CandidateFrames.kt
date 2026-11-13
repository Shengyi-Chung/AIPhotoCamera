package com.aiaa4435.camera.detect

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 候选构图生成。
 *
 * ## 为什么给候选而不是给指令
 *
 * SmartEye（CHI '19）的核心交互是：底部列出几个候选构图，用户点选。
 *
 * 论文用户访谈原话：
 * > "The five recommended compositions are sometimes so satisfying that I can't even make a choice."
 * > "I felt like I was getting better at taking photos with this feature."
 *
 * 相比"让 AI 告诉你往哪挪"，候选列表的优势：
 * - **保持用户主导权**：AI 提供选项，人做决定
 * - **容错**：某个候选不好，用户选别的就行，不会破坏信任
 * - **可探索**：用户能看到"原来还可以这样拍"
 *
 * ## 生成策略
 *
 * 基于显著区域的位置，生成若干"如果把主体放到好位置"的取景框。
 * 每个候选框代表一种构图选择，用户移动手机构建出对应的画面。
 */
object CandidateFrames {

    /** 一个候选构图 */
    data class Candidate(
        /** 推荐取景区域（归一化 0..1） */
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        /** 这个候选的构图名称 */
        val name: String,
        /** 预期得分 0..100 */
        val score: Int
    )

    /**
     * 生成候选构图。
     *
     * @param salient 当前显著区域，null = 没有明确主体
     * @param horizonAngle 当前水平线角度
     */
    fun generate(salient: Subject?, horizonAngle: Float = 0f): List<Candidate> {
        if (salient == null) return emptyList()

        val list = ArrayList<Candidate>(4)

        // ---- 候选 1：主体放到三分交点 ----
        list.add(placeAt(salient, 1f / 3f, 1f / 3f, "三分法·左上"))
        list.add(placeAt(salient, 2f / 3f, 1f / 3f, "三分法·右上"))

        // ---- 候选 2：主体居中 ----
        list.add(placeAt(salient, 0.5f, 0.5f, "居中"))

        // ---- 候选 3：保持当前 ----
        // 当前取景也算一个候选（SmartEye 里用户会看到"第一个推荐就是我自己拍的原图"）
        val curScore = CompositionScorer.score(salient, horizonAngle, true)
        list.add(
            Candidate(
                left = 0f, top = 0f, right = 1f, bottom = 1f,
                name = "当前",
                score = curScore.total
            )
        )

        // 去重 + 按分数排序
        return list
            .distinctBy { "${it.left.toInt()}_${it.top.toInt()}_${it.right.toInt()}_${it.bottom.toInt()}" }
            .sortedByDescending { it.score }
            .take(3)
    }

    /**
     * 计算"如果希望主体中心落在 (tx, ty)，取景框应该在哪"。
     *
     * 取景框保持当前宽高比 1:1（简化），主体在框内的相对位置是 (tx, ty)。
     * 框不能超出画面。
     */
    private fun placeAt(s: Subject, tx: Float, ty: Float, name: String): Candidate {
        // 框的大小：让主体占框的合适比例
        // 主体宽 0.25 → 框宽约 0.6；主体宽 0.1 → 框宽约 0.45
        val frameW = (s.width / 0.42f).coerceIn(0.40f, 1f)
        val frameH = (s.height / 0.42f).coerceIn(0.40f, 1f)

        // 框左上角：让主体中心落在框内的 (tx, ty) 处
        var left = s.cx - tx * frameW
        var top = s.cy - ty * frameH

        // 夹进画面
        left = left.coerceIn(0f, max(0f, 1f - frameW))
        top = top.coerceIn(0f, max(0f, 1f - frameH))

        val right = min(1f, left + frameW)
        val bottom = min(1f, top + frameH)

        // 按这个框重算得分：把主体映射到框内坐标再评
        val projected = Subject(
            left = if (frameW > 0f) (s.left - left) / frameW else s.left,
            top = if (frameH > 0f) (s.top - top) / frameH else s.top,
            right = if (frameW > 0f) (s.right - left) / frameW else s.right,
            bottom = if (frameH > 0f) (s.bottom - top) / frameH else s.bottom
        )
        val sc = CompositionScorer.score(projected)

        return Candidate(left, top, right, bottom, name, sc.total)
    }
}
